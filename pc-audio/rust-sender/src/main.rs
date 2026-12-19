use std::{
    error::Error,
    io::{self, ErrorKind},
    net::{Ipv4Addr, SocketAddrV4, UdpSocket},
    sync::{atomic::{AtomicBool, Ordering}, Arc},
    thread,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

type Result<T> = std::result::Result<T, Box<dyn Error>>;
const RATE: u32 = 48_000;
const FRAMES: usize = 240;
const HEADER: usize = 20;
const PAYLOAD: usize = FRAMES * 4;
const PACKET: usize = HEADER + PAYLOAD;

fn header(session: u32, sequence: u32) -> [u8; HEADER] {
    let mut h = [0; HEADER];
    h[..4].copy_from_slice(b"PL01");
    h[4..8].copy_from_slice(&session.to_le_bytes());
    h[8..12].copy_from_slice(&sequence.to_le_bytes());
    h[12..16].copy_from_slice(&RATE.to_le_bytes());
    h[16..18].copy_from_slice(&(FRAMES as u16).to_le_bytes());
    h[18] = 2;
    h
}

fn attenuate(bytes: &mut [u8], percent: u8) {
    if percent == 100 { return; }
    for pair in bytes.chunks_exact_mut(2) {
        let v = i16::from_le_bytes([pair[0],pair[1]]) as i32;
        pair.copy_from_slice(&((v * percent as i32 / 100) as i16).to_le_bytes());
    }
}

struct Sender {
    volume: u8,
    socket: UdpSocket,
    data: [u8; PACKET],
    filled: usize,
    sequence: u32,
    session: u32,
    sent: u64,
    dropped: u64,
}

impl Sender {
    fn new(ip: Ipv4Addr, port: u16) -> io::Result<Self> {
        let socket = UdpSocket::bind("0.0.0.0:0")?;
        socket.connect(SocketAddrV4::new(ip, port))?;
        socket.set_nonblocking(true)?;
        // Stream identifier, not an authentication token.
        let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
        let session = (now.as_nanos() as u32) ^ std::process::id().rotate_left(11);
        let mut data = [0; PACKET];
        data[..HEADER].copy_from_slice(&header(session, 0));
        Ok(Self { volume: 100, socket, data, filled: 0, sequence: 0, session, sent: 0, dropped: 0 })
    }

    fn pcm(&mut self, pcm: &[u8]) -> io::Result<()> {
        if pcm.len() % 4 != 0 {
            return Err(io::Error::new(ErrorKind::InvalidData, "PCM not stereo-frame aligned"));
        }
        let mut offset = 0;
        while offset < pcm.len() {
            let count = (PAYLOAD - self.filled).min(pcm.len() - offset);
            let dest = HEADER + self.filled;
            self.data[dest..dest + count].copy_from_slice(&pcm[offset..offset + count]);
            offset += count;
            self.filled += count;
            if self.filled == PAYLOAD {
                self.data[..HEADER].copy_from_slice(&header(self.session, self.sequence));
                self.sequence = self.sequence.wrapping_add(1);
                self.filled = 0;
                attenuate(&mut self.data[HEADER..], self.volume);
                match self.socket.send(&self.data) {
                    Ok(PACKET) => self.sent += 1,
                    Ok(_) => self.dropped += 1,
                    Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut | ErrorKind::ConnectionReset)
                        || e.raw_os_error() == Some(10055) => self.dropped += 1,
                    Err(e) => return Err(e),
                }
            }
        }
        Ok(())
    }
}

#[cfg(windows)]
fn capture(sender: &mut Sender, running: &AtomicBool) -> Result<()> {
    use wasapi::{initialize_mta, DeviceEnumerator, Direction, SampleType, StreamMode, WaveFormat};
    initialize_mta().ok()?;
    let enumerator = DeviceEnumerator::new()?;
    let endpoint = enumerator.get_default_device(&Direction::Render)?;
    let mut client = endpoint.get_iaudioclient()?;
    // The Windows shared engine converts to 48 kHz, stereo PCM16.
    let format = WaveFormat::new(16, 16, &SampleType::Int, RATE as usize, 2, None);
    let (default_period, min_period) = client.get_device_period()?;
    let mode = StreamMode::EventsShared { autoconvert: true, buffer_duration_hns: min_period };
    // Capture on a render endpoint selects WASAPI loopback, not microphone input.
    client.initialize_client(&format, &Direction::Capture, &mode)?;
    let event = client.set_get_eventhandle()?;
    let cap = client.get_audiocaptureclient()?;
    let mut data = vec![0u8; client.get_buffer_size()? as usize * 4];
    let mut last_report = Instant::now();
    let mut discontinuities = 0u64;
    println!("WASAPI PCM16 48000 Hz stereo | engine period {:.1} ms", default_period as f64 / 10_000.0);
    client.start_stream()?;
    let outcome = (|| -> Result<()> {
        while running.load(Ordering::Relaxed) {
            // Periodic drain is a fallback for unusual drivers that miss events.
            let _ = event.wait_for_event(10);
            while running.load(Ordering::Relaxed) {
                let next = cap.get_next_packet_size()?.unwrap_or(0) as usize;
                if next == 0 { break; }
                if data.len() < next * 4 { data.resize(next * 4, 0); }
                let (frames, info) = cap.read_from_device(&mut data)?;
                let len = frames as usize * 4;
                if len == 0 { break; }
                if info.flags.data_discontinuity { discontinuities += 1; }
                if info.flags.silent { data[..len].fill(0); }
                sender.pcm(&data[..len])?;
            }
            if last_report.elapsed() >= Duration::from_secs(2) {
                println!("UDP sent {} | dropped {} | capture discontinuities {}", sender.sent, sender.dropped, discontinuities);
                last_report = Instant::now();
            }
        }
        Ok(())
    })();
    let stop = client.stop_stream();
    outcome?;
    stop?;
    Ok(())
}

#[cfg(not(windows))]
fn capture(_: &mut Sender, _: &AtomicBool) -> Result<()> {
    Err("WASAPI capture requires Windows. Use --tone for a network test.".into())
}

fn tone(sender: &mut Sender, running: &AtomicBool) -> Result<()> {
    let mut due = Instant::now();
    let mut index = 0_u64;
    let mut data = [0u8; PAYLOAD];
    while running.load(Ordering::Relaxed) {
        let now = Instant::now();
        if due > now { thread::sleep(due - now); }
        if Instant::now().saturating_duration_since(due) > Duration::from_millis(100) {
            due = Instant::now(); // never send hundreds of old packets after suspension
        }
        for f in data.chunks_exact_mut(4) {
            let p = (index % RATE as u64) as f64;
            let envelope = if p < 4000.0 { (p / 240.0).min((4000.0-p)/240.0).min(1.0) } else { 0.0 };
            let v = (6000.0 * envelope * (std::f64::consts::TAU * 880.0 * p / RATE as f64).sin()) as i16;
            let bytes = v.to_le_bytes();
            f[..2].copy_from_slice(&bytes);
            f[2..].copy_from_slice(&bytes);
            index = index.wrapping_add(1);
        }
        sender.pcm(&data)?;
        due += Duration::from_millis(5);
    }
    Ok(())
}

fn main() -> Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.is_empty() || args.iter().any(|a| a == "--help" || a == "-h") {
        println!("fireplay-pc-sender FIRE_TV_IP [port] [--tone] [--volume 0..100]");
        return Ok(());
    }
    let ip: Ipv4Addr = args[0].parse()?;
    let mut port = 5055u16;
    let mut test = false;
    let mut port_set = false;
    let mut volume: u8 = 100;
    let mut options = args.iter().skip(1);
    while let Some(arg) = options.next() {
        if arg == "--volume" {
            volume = options.next().ok_or("Missing volume")?.parse()?;
            if volume > 100 { return Err("Volume must be 0..100".into()); }
            continue;
        }
        if arg == "--tone" { test = true; }
        else if !port_set { port = arg.parse()?; port_set = true; }
        else { return Err(format!("Unknown argument: {arg}").into()); }
    }
    if port < 1024 { return Err("Port must be >= 1024".into()); }
    let running = Arc::new(AtomicBool::new(true));
    let signal = Arc::clone(&running);
    ctrlc::set_handler(move || signal.store(false, Ordering::Relaxed))?;
    let mut sender = Sender::new(ip, port)?;
    sender.volume = volume;
    println!("FirePlay PC Audio ({volume}%) -> {ip}:{port} | Ctrl+C stops");
    if test { tone(&mut sender, &running) } else { capture(&mut sender, &running) }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn volume_scales_both_channels() {
        let mut pcm = [0,128,254,127];
        attenuate(&mut pcm,50);
        assert_eq!(pcm,[0,192,255,63]);
        attenuate(&mut pcm,0);
        assert_eq!(pcm,[0;4]);
    }
    #[test]
    fn header_layout() {
        let h = header(0x1234_5678, u32::MAX);
        assert_eq!(&h[..4], b"PL01");
        assert_eq!(&h[4..8], &[0x78, 0x56, 0x34, 0x12]);
        assert_eq!(&h[8..12], &[0xff; 4]);
        assert_eq!(&h[12..16], &48_000u32.to_le_bytes());
        assert_eq!(&h[16..18], &240u16.to_le_bytes());
        assert_eq!(&h[18..], &[2, 0]);
        assert_eq!(PACKET, 980);
    }
}
