package org.fireplay.pcaudio;
import static org.fireplay.pcaudio.Calibration.Action.*;
public class CalibrationTest {
    static void check(boolean b){ if(!b)throw new AssertionError(); }
    static Calibration.Action trial(Calibration c, int errors, int speed, double q) {
        Object source=new Object();
        c.reset(0);
        for(int i=1;i<=50;i++){
            Calibration.Action a=c.tick(500*i,new Calibration.Sample(source,i*speed,
                i>6 ? errors : 0,0,i*24000,q));
            if(a!=WAIT)return a;
        }
        throw new AssertionError();
    }
    public static void main(String[] args) {
        Calibration c=new Calibration();
        for(int i=0;i<10;i++)check(trial(c,i==8?1:0,100,i==8?1:i==4?5:i==1?7:25)==NEXT);
        check(c.net()==15 && c.track()==15);
        check(trial(c,1,100,5)==NEXT);
        check(c.net()==15 && c.track()==20);
        check(trial(c,0,100,7)==SAVE);
        c=new Calibration();
        for(int i=0;i<10;i++)check(trial(c,1,100,5)==(i==9?ABORT:NEXT));
        c=new Calibration(); check(trial(c,0,40,5)==ABORT);
        c=new Calibration(); c.reset(0); check(c.tick(15500,null)==ABORT);
        c=new Calibration(); c.reset(0);
        check(c.tick(500,new Calibration.Sample(new Object(),100,0,0,100,10))==WAIT);
        check(c.tick(1000,null)==ABORT);
        System.out.println("PASS: profile ranking, retry, save, all unstable, irregular, timeout, interruption");
    }
}
