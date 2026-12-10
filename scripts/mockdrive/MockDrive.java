// A mock drive for a phone on adb: fixes with speed and bearing. `cmd location providers
// set-test-provider-location` takes neither, and a fix without them leaves the dot parked and
// the speed at 0, so driving mode's alerts never run. This feeds a test provider through
// ILocationManager as the shell user, which may set mock locations once allowed.
//
// Build (JDK 17 and the SDK's d8):
//   javac -source 11 -target 11 -cp $SDK/platforms/android-35/android.jar -d out MockDrive.java
//   $SDK/build-tools/36.0.0/d8 --output dex out/MockDrive.class
//   adb push dex/classes.dex /data/local/tmp/mockdrive.dex
// Run (the provider must exist, and the shell must be allowed to mock):
//   adb shell appops set com.android.shell android:mock_location allow
//   adb shell cmd location providers add-test-provider gps --supportsSpeed --supportsBearing
//   adb shell cmd location providers set-test-provider-enabled gps true
//   adb shell CLASSPATH=/data/local/tmp/mockdrive.dex app_process / MockDrive /data/local/tmp/drive.txt
// drive.txt: one fix per line, lat,lon,speedMps,bearingDeg[,sleepMs[,ageMs]], sent in order, 1 s
// apart by default on a fixed schedule (a slow send does not push the rest back). ageMs stamps the
// fix that long before it is sent, the delay a real GPS fix reaches the app with (about 150 ms on a
// Pixel 9). Each send prints its number and SystemClock.elapsedRealtime, to line a run up with logcat. Afterwards remove the provider, set the appop back to default and check that
// `dumpsys location | grep -ci mock` prints 0. A provider left behind has crashed system_server
// later; reboot only if it will not go away.
//
// A recorded trip (a file whose first line starts with META) is played as it was driven: its GPS
// fixes with their speed, bearing and accuracy, spaced as they were recorded (network fixes are
// left out). At the first send it sets debug.vela.tune.gyroTraceAt to the elapsedRealtime at which
// the trip's start (its META time, the nav trace's t_ms 0) falls, so with debug.vela.tune.gyroTrace
// naming the trip's nav trace the drive arrow turns at the drive's recorded yaw rate (SPEC 11.5):
//   adb push <trip>.csv /data/local/tmp/trip.csv
//   adb push <trip>-navtrace.csv /sdcard/Android/data/app.vela/files/gyro.csv
//   adb shell setprop debug.vela.tune.gyroTrace gyro.csv
//   (hold the mock at the trip's first fix, start the drive in Vela, then)
//   adb shell CLASSPATH=/data/local/tmp/mockdrive.dex app_process / MockDrive /data/local/tmp/trip.csv
// Each send then also prints the fix's trace time (t=). Clear both properties afterwards:
//   adb shell setprop debug.vela.tune.gyroTrace "''"; adb shell setprop debug.vela.tune.gyroTraceAt "''"
import android.location.Location;
import android.os.IBinder;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Method;

/** Feeds a test provider fixes WITH speed and bearing (the shell's cmd location cannot), as the
 *  shell user through ILocationManager. Lines: lat,lon,speedMps,bearingDeg[,sleepMs[,ageMs]]. */
public class MockDrive {
    public static void main(String[] args) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "location");
        Object ilm = Class.forName("android.location.ILocationManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
        Method set = null;
        for (Method m : ilm.getClass().getMethods()) if (m.getName().equals("setTestProviderLocation")) { set = m; break; }
        if (set == null) throw new RuntimeException("no setTestProviderLocation");
        int argc = set.getParameterTypes().length;
        String provider = args.length > 1 ? args[1] : "gps";
        BufferedReader r = new BufferedReader(new FileReader(args[0]));
        String line; int n = 0;
        long due = SystemClock.elapsedRealtime();
        // A recorded trip: its start time (META) and the time of the fix before, for the spacing.
        long tripStart = Long.MIN_VALUE;
        long prevT = Long.MIN_VALUE;
        while ((line = r.readLine()) != null) {
            line = line.trim(); if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split(",");
            if (p[0].equals("META")) { tripStart = p.length > 2 ? Long.parseLong(p[2]) : 0L; continue; }
            Location loc = new Location(provider);
            long sleep, age, t = 0L;
            if (tripStart != Long.MIN_VALUE) {
                // A trip line: a fix is lat,lng,t,bearing,speed,offRoute,accuracy,provider,...; any
                // other line (a route block, a note, an engine input) starts with a letter.
                if (p.length < 5 || p[0].replace("-", "").isEmpty() || !Character.isDigit(p[0].replace("-", "").charAt(0))) continue;
                if (p.length > 7 && !p[7].isEmpty() && !p[7].equals("gps")) continue;
                t = Long.parseLong(p[2]);
                if (prevT != Long.MIN_VALUE) {
                    // The wait before this fix is its gap from the one before.
                    long gap = Math.max(0L, t - prevT);
                    due += gap;
                    long wait = due - SystemClock.elapsedRealtime();
                    if (wait > 0) Thread.sleep(wait);
                } else {
                    due = SystemClock.elapsedRealtime();
                }
                prevT = t;
                loc.setLatitude(Double.parseDouble(p[0]));
                loc.setLongitude(Double.parseDouble(p[1]));
                loc.setBearing(Float.parseFloat(p[3]));
                loc.setSpeed(Float.parseFloat(p[4]));
                loc.setAccuracy(p.length > 6 && !p[6].isEmpty() ? Math.max(1f, Float.parseFloat(p[6])) : 5f);
                sleep = 0L; age = 0L;
            } else {
                loc.setLatitude(Double.parseDouble(p[0]));
                loc.setLongitude(Double.parseDouble(p[1]));
                loc.setSpeed(Float.parseFloat(p[2]));
                loc.setBearing(Float.parseFloat(p[3]));
                loc.setAccuracy(5f);
                age = p.length > 5 ? Long.parseLong(p[5]) : 0L;
                sleep = p.length > 4 ? Long.parseLong(p[4]) : 1000L;
            }
            loc.setTime(System.currentTimeMillis() - age);
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos() - age * 1_000_000L);
            Object[] a = argc == 4 ? new Object[]{provider, loc, "com.android.shell", null} : new Object[]{provider, loc, "com.android.shell"};
            set.invoke(ilm, a);
            n++;
            if (tripStart != Long.MIN_VALUE) {
                long er = SystemClock.elapsedRealtime();
                // The nav trace's clock: t_ms counts from the trip's META time.
                if (n == 1) setprop("debug.vela.tune.gyroTraceAt", Long.toString(er - (t - tripStart)));
                System.out.println(n + " er=" + er + " t=" + (t - tripStart) + " v=" + p[4] + " b=" + p[3]);
                continue;
            }
            System.out.println(n + " er=" + SystemClock.elapsedRealtime() + " v=" + p[2] + " b=" + p[3]);
            due += sleep;
            long wait = due - SystemClock.elapsedRealtime();
            if (wait > 0) Thread.sleep(wait);
        }
    }

    /** Sets a debug property as the shell user may. */
    private static void setprop(String key, String value) {
        try {
            Runtime.getRuntime().exec(new String[]{"setprop", key, value}).waitFor();
        } catch (Exception e) {
            System.out.println("could not set " + key + ": run adb shell setprop " + key + " " + value);
        }
    }
}
