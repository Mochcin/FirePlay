using System;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Threading;

namespace PentaAudio {
    // All the COM interfaces declare the original native vtable order.
    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator {
        [PreserveSig] int EnumAudioEndpoints(int flow, uint mask, out IntPtr collection);
        [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out IMMDevice device);
    }
    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice {
        [PreserveSig] int Activate(ref Guid iid, uint clsctx, IntPtr args, [MarshalAs(UnmanagedType.IUnknown)] out object obj);
    }
    [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioClient {
        [PreserveSig] int Initialize(int mode, uint flags, long duration, long periodicity, IntPtr format, IntPtr session);
        [PreserveSig] int GetBufferSize(out uint frames);
        [PreserveSig] int GetStreamLatency(out long latency);
        [PreserveSig] int GetCurrentPadding(out uint frames);
        [PreserveSig] int IsFormatSupported(int mode, IntPtr format, out IntPtr closest);
        [PreserveSig] int GetMixFormat(out IntPtr format);
        [PreserveSig] int GetDevicePeriod(out long defaultPeriod, out long minimumPeriod);
        [PreserveSig] int Start();
        [PreserveSig] int Stop();
        [PreserveSig] int Reset();
        [PreserveSig] int SetEventHandle(IntPtr handle);
        [PreserveSig] int GetService(ref Guid iid, [MarshalAs(UnmanagedType.IUnknown)] out object obj);
    }
    [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioCaptureClient {
        [PreserveSig] int GetBuffer(out IntPtr data, out uint frames, out uint flags, out ulong devicePos, out ulong qpcPos);
        [PreserveSig] int ReleaseBuffer(uint frames);
        [PreserveSig] int GetNextPacketSize(out uint frames);
    }

    sealed class DatagramSender : IDisposable {
        readonly Socket socket;
        readonly byte[] packet;
        readonly int frames;
        readonly uint session;
        uint sequence;
        int filled;
        public long Sent { get; private set; }
        public DatagramSender(IPAddress address, int port, int rate) {
            frames = rate / 200;
            packet = new byte[20 + frames * 4];
            packet[0] = (byte)'P'; packet[1] = (byte)'L'; packet[2] = (byte)'0'; packet[3] = (byte)'1';
            byte[] random = new byte[4];
            using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(random);
            session = BitConverter.ToUInt32(random, 0);
            Put32(4, session); Put32(12, (uint)rate);
            packet[16] = (byte)frames; packet[17] = (byte)(frames >> 8);
            packet[18] = 2; packet[19] = 0;
            socket = new Socket(address.AddressFamily, SocketType.Dgram, ProtocolType.Udp);
            socket.SendBufferSize = 8192;
            socket.Connect(new IPEndPoint(address, port));
            socket.Blocking = false;
        }
        void Put32(int i, uint n) {
            for (int j = 0; j < 4; j++) packet[i+j] = (byte)(n >> (j*8));
        }
        public void Add(short l, short r) {
            int p = 20 + filled * 4;
            packet[p] = (byte)l; packet[p+1] = (byte)(l >> 8);
            packet[p+2] = (byte)r; packet[p+3] = (byte)(r >> 8);
            if (++filled == frames) {
                Put32(8, sequence++);
                filled = 0;
                try { socket.Send(packet); Sent++; }
                catch (SocketException e) {
                    // A missed datagram must not be retried; stale audio increases latency.
                    if (e.SocketErrorCode != SocketError.WouldBlock &&
                        e.SocketErrorCode != SocketError.TimedOut &&
                        e.SocketErrorCode != SocketError.NoBufferSpaceAvailable &&
                        e.SocketErrorCode != SocketError.ConnectionReset) throw;
                }
            }
        }
        public void Dispose() { socket.Dispose(); }
    }

    sealed class MixFormat {
        public readonly int Rate, Channels, Bits, Block;
        public readonly bool IsFloat;
        public MixFormat(IntPtr p) {
            int tag = (ushort)Marshal.ReadInt16(p, 0);
            Channels = (ushort)Marshal.ReadInt16(p, 2);
            Rate = Marshal.ReadInt32(p, 4);
            Block = (ushort)Marshal.ReadInt16(p, 12);
            Bits = (ushort)Marshal.ReadInt16(p, 14);
            if (tag == 0xfffe) {
                if ((ushort)Marshal.ReadInt16(p, 16) < 22) throw new Exception("Invalid WAVEFORMATEXTENSIBLE.");
                Guid sub = (Guid)Marshal.PtrToStructure(IntPtr.Add(p, 24), typeof(Guid));
                if (sub == new Guid("00000003-0000-0010-8000-00aa00389b71")) tag = 3;
                else if (sub == new Guid("00000001-0000-0010-8000-00aa00389b71")) tag = 1;
                else throw new Exception("Unsupported audio subtype: " + sub);
            }
            IsFloat = tag == 3;
            if ((tag != 1 && tag != 3) || (IsFloat && Bits != 32) ||
                (!IsFloat && Bits != 16 && Bits != 24 && Bits != 32) ||
                (Channels != 1 && Channels != 2) || (Rate != 44100 && Rate != 48000) ||
                Block != Channels * (Bits / 8))
                throw new Exception("Set the Windows output to mono/stereo 44.1 or 48 kHz PCM in mmsys.cpl. Current: " +
                    Rate + " Hz, " + Channels + " channels, " + Bits + " bits, tag " + tag);
        }
        public short Sample(byte[] bytes, int index) {
            if (IsFloat) {
                float v = BitConverter.ToSingle(bytes, index);
                if (float.IsNaN(v)) return 0;
                if (v >= 1) return short.MaxValue;
                if (v <= -1) return short.MinValue;
                return (short)Math.Round(v * 32767);
            }
            if (Bits == 16) return BitConverter.ToInt16(bytes,index);
            if (Bits == 32) return (short)(BitConverter.ToInt32(bytes,index) >> 16);
            return (short)((bytes[index+1] | (bytes[index+2]<<8)));
        }
    }

    static class Program {
        static volatile bool running = true;
        static void Check(int hr) { if (hr < 0) Marshal.ThrowExceptionForHR(hr); }
        static void Release(object obj) { if (obj != null && Marshal.IsComObject(obj)) Marshal.ReleaseComObject(obj); }
        [DllImport("avrt.dll", CharSet=CharSet.Unicode)] static extern IntPtr AvSetMmThreadCharacteristics(string taskName, out uint index);
        [DllImport("avrt.dll")] static extern bool AvRevertMmThreadCharacteristics(IntPtr handle);

        [MTAThread]
        public static int Main(string[] args) {
            if (args.Length == 0 || args[0] == "--help" || args[0] == "-h") {
                Console.WriteLine("PentaAudioSender.exe [Fire TV IPv4] [UDP port] [--tone]");
                return 0;
            }
            try {
                IPAddress address = IPAddress.Parse(args[0]);
                if (address.AddressFamily != AddressFamily.InterNetwork) throw new Exception("Use an IPv4 address.");
                int port = args.Length > 1 ? int.Parse(args[1]) : 5055;
                if (port < 1024 || port > 65535) throw new Exception("Port must be 1024-65535.");
                if (args.Length > 3 || (args.Length == 3 && args[2] != "--tone")) throw new Exception("Unknown argument. Use --help.");
                Console.CancelKeyPress += delegate(object s, ConsoleCancelEventArgs e) { e.Cancel = true; running = false; };
                Console.WriteLine("PentaAudio v0.1.0 -> " + address + ":" + port + "/UDP");
                Console.WriteLine("Ctrl+C = stop. Receiver must be open on the Fire TV.");
                if (args.Length == 3) RunTone(address, port);
                else RunCapture(address, port);
                return 0;
            } catch (Exception ex) { Console.Error.WriteLine(ex.ToString()); return 1; }
        }

        static void RunCapture(IPAddress address, int port) {
            object enumeratorObj = null; IMMDevice device = null;
            IAudioClient client = null; IAudioCaptureClient capture = null;
            IntPtr formatPtr = IntPtr.Zero, mmcss = IntPtr.Zero;
            bool started = false;
            using (AutoResetEvent wake = new AutoResetEvent(false)) {
                try {
                    enumeratorObj = Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467c-8E3D-C4579291692E")));
                    var enumerator = (IMMDeviceEnumerator)enumeratorObj;
                    Check(enumerator.GetDefaultAudioEndpoint(0, 1, out device)); // render, multimedia
                    Guid iid = typeof(IAudioClient).GUID; object obj;
                    Check(device.Activate(ref iid, 23, IntPtr.Zero, out obj)); client = (IAudioClient)obj;
                    Check(client.GetMixFormat(out formatPtr));
                    MixFormat fmt = new MixFormat(formatPtr);
                    const uint loopback = 0x00020000, eventCallback = 0x00040000;
                    // 20ms requested ring; shared-mode engine period is set by Windows.
                    Check(client.Initialize(0, loopback | eventCallback, 200000, 0, formatPtr, IntPtr.Zero));
                    Check(client.SetEventHandle(wake.SafeWaitHandle.DangerousGetHandle()));
                    iid = typeof(IAudioCaptureClient).GUID;
                    Check(client.GetService(ref iid, out obj)); capture = (IAudioCaptureClient)obj;
                    long enginePeriod, minPeriod; Check(client.GetDevicePeriod(out enginePeriod, out minPeriod));
                    Console.WriteLine("WASAPI: " + fmt.Rate + " Hz, " + fmt.Channels + " ch, " + fmt.Bits +
                        " bit; engine period " + (enginePeriod / 10000.0).ToString("F1") + " ms.");
                    Console.WriteLine("Sending PCM16 stereo, ~5 ms per datagram. Play audio on the default output.");
                    byte[] data = new byte[0];
                    uint threadIndex; mmcss = AvSetMmThreadCharacteristics("Audio", out threadIndex);
                    using (var sender = new DatagramSender(address, port, fmt.Rate)) {
                        Check(client.Start()); started = true;
                        Stopwatch timer = Stopwatch.StartNew(); long report = 0, discontinuities = 0;
                        while (running) {
                            wake.WaitOne(10); // also drain if the event is not signaled on this driver
                            uint next;
                            Check(capture.GetNextPacketSize(out next));
                            while (next > 0 && running) {
                                IntPtr ptr; uint count, flags; ulong dev, qpc;
                                Check(capture.GetBuffer(out ptr, out count, out flags, out dev, out qpc));
                                if (count == 0) break;
                                try {
                                    if ((flags & 1) != 0) discontinuities++;
                                    bool silent = (flags & 2) != 0;
                                    int size = checked((int)count * fmt.Block);
                                    if (!silent) {
                                        if (data.Length < size) data = new byte[size];
                                        Marshal.Copy(ptr, data, 0, size);
                                    }
                                    for (int i = 0; i < size; i += fmt.Block) {
                                        short l = silent ? (short)0 : fmt.Sample(data, i);
                                        short r = silent || fmt.Channels == 1 ? l : fmt.Sample(data, i + fmt.Bits / 8);
                                        sender.Add(l, r);
                                    }
                                } finally { Check(capture.ReleaseBuffer(count)); }
                                Check(capture.GetNextPacketSize(out next));
                            }
                            if (timer.ElapsedMilliseconds - report >= 2000) {
                                report = timer.ElapsedMilliseconds;
                                Console.WriteLine("UDP sent: " + sender.Sent + " | capture discontinuities: " + discontinuities);
                            }
                        }
                    }
                } finally {
                    if (started && client != null) client.Stop();
                    if (mmcss != IntPtr.Zero) AvRevertMmThreadCharacteristics(mmcss);
                    if (formatPtr != IntPtr.Zero) Marshal.FreeCoTaskMem(formatPtr);
                    Release(capture); Release(client); Release(device); Release(enumeratorObj);
                }
            }
        }

        static void RunTone(IPAddress address, int port) {
            Console.WriteLine("Test mode: 880 Hz, short pulse every second (no WASAPI). Press Ctrl+C.");
            const int rate = 48000, frames = 240;
            using (var sender = new DatagramSender(address, port, rate)) {
                var timer = Stopwatch.StartNew(); long n = 0, start = 0;
                while (running) {
                    double due = start + n * 1000.0 / rate;
                    double delay = due - timer.Elapsed.TotalMilliseconds;
                    if (delay > 1) { Thread.Sleep(1); continue; }
                    // If the process was suspended, don't flood the network with old audio.
                    if (delay < -100) { start = timer.ElapsedMilliseconds - n * 1000 / rate; }
                    for (int i = 0; i < frames; i++, n++) {
                        long phase = n % rate;
                        double envelope = phase < rate / 12 ? Math.Min(1.0, Math.Min(phase / 240.0, (rate/12-phase)/240.0)) : 0;
                        short v = (short)(6000 * envelope * Math.Sin(2 * Math.PI * 880 * phase / rate));
                        sender.Add(v, v);
                    }
                }
            }
        }
    }
}
