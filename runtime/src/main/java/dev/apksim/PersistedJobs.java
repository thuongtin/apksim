package dev.apksim;

import android.app.job.JobInfo;
import android.app.job.JobWorkItem;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.net.NetworkRequest;
import android.os.PersistableBundle;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;
import org.robolectric.RuntimeEnvironment;

/**
 * The jobs scheduled with setPersisted(true), as JobStore keeps them over a restart of the device: here over closing the
 * app and opening it on the same data. In {@code <slot>.device/jobs}, so {@code --fresh}, {@code ctl.py erase}, backups
 * and instance delete take it with the rest of the slot, and the app never sees it. The app's own package in its default
 * process only; none in a test run, which has no slot.
 *
 * <p>What is kept is what AOSP 17's JobStore writes: the job, its work (not items with an Intent or a URI grant) and the
 * window it may first run in as wall clock times. Not how often it has failed. The file is replaced whole, off the main
 * thread, shortly after a change and once more on the way out. One that is damaged or of another version is ignored, and
 * stays where it is until there are jobs to save: it is then set aside as {@code jobs.unreadable}.
 */
final class PersistedJobs {
  private static final String FILE = "jobs";
  private static final int MAGIC = 0x41504b4a;  // "APKJ"
  private static final int VERSION = 1;
  private static final long COALESCE_MILLIS = 100;

  /** A job as the file has it: {@code earliest} 0 and {@code latest} Long.MAX_VALUE for none, both wall clock. */
  record Saved(String namespace, JobInfo job, long earliest, long latest, List<JobWorkItem> work) {}

  private static final AtomicBoolean pending = new AtomicBoolean();
  private static volatile ScheduledExecutorService writer;
  private static volatile Path file;  // null: nothing is kept
  private static byte[] written;  // guarded by the class
  private static boolean unreadable;  // guarded by the class: the file holds what this launch could not read

  /** Once the package manager has the app and before its code runs: what an earlier run left, and keeping it from now. */
  static synchronized void load() {
    Path dir = SlotDevice.currentDir();
    String pkg = System.getProperty("apksim.package");
    if (dir == null || pkg == null || AppProcesses.other()) return;
    file = dir.resolve(FILE);
    written = null;
    unreadable = false;
    try {
      written = Files.readAllBytes(file);
      ShadowSimJobScheduler.restore(pkg, usable(pkg, parse(pkg, written)));
    } catch (NoSuchFileException e) {
      // None saved.
    } catch (IOException | RuntimeException e) {
      written = null;  // so that no job to save leaves the file as it is
      unreadable = true;
      System.err.println("[apksim] persisted jobs ignored: " + file + ": " + e);
    }
  }

  /** The jobs or their work changed. Any thread, with any lock held. */
  static void changed() {
    if (file == null || !pending.compareAndSet(false, true)) return;
    ScheduledExecutorService w = writer;
    if (w == null) {
      synchronized (pending) {
        w = writer;
        if (w == null) {
          writer = w = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "apksim-jobs-writer");
            t.setDaemon(true);
            return t;
          });
        }
      }
    }
    w.schedule(PersistedJobs::flush, COALESCE_MILLIS, TimeUnit.MILLISECONDS);
  }

  /** Writes what is not yet written. */
  static synchronized void flush() {
    pending.set(false);
    if (file == null) return;
    try {
      byte[] now = serialize(System.getProperty("apksim.package"));
      if (Arrays.equals(now, written)) return;
      if (now == null) {
        Files.deleteIfExists(file);
      } else {
        if (unreadable) {  // another version's jobs, say: one copy, replaced by the next unreadable file
          Files.move(file, file.resolveSibling(FILE + ".unreadable"), StandardCopyOption.REPLACE_EXISTING);
          unreadable = false;
        }
        SlotDevice.publish(file, now);
      }
      written = now;
    } catch (IOException | RuntimeException e) {
      System.err.println("[apksim] could not save persisted jobs: " + e);
    }
  }

  /** The last write: what becomes of the scheduler after this is not the slot's. */
  static synchronized void close() {
    flush();
    file = null;
    written = null;
  }

  /** Null: no persisted job, so no file. */
  private static byte[] serialize(String pkg) throws IOException {
    List<Saved> jobs = ShadowSimJobScheduler.persisted(pkg);
    if (jobs.isEmpty()) return null;
    List<byte[]> records = new ArrayList<>();
    for (Saved s : jobs) {
      try {
        records.add(record(s));
      } catch (IOException | RuntimeException | org.xmlpull.v1.XmlPullParserException e) {
        // Extras that do not go to XML: a device cannot write that job either.
        System.err.println("[apksim] job " + s.job().getId() + " is not persisted: " + e);
      }
    }
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(body);
    string(out, pkg);
    out.writeInt(records.size());
    for (byte[] r : records) out.write(r);
    ByteArrayOutputStream all = new ByteArrayOutputStream();
    DataOutputStream head = new DataOutputStream(all);
    head.writeInt(MAGIC);
    head.writeInt(VERSION);
    head.writeInt(body.size());
    body.writeTo(head);
    CRC32 crc = new CRC32();
    crc.update(body.toByteArray());
    head.writeLong(crc.getValue());
    return all.toByteArray();
  }

  private static List<Saved> parse(String pkg, byte[] bytes) throws IOException {
    DataInputStream head = new DataInputStream(new ByteArrayInputStream(bytes));
    if (head.readInt() != MAGIC) throw new IOException("not a jobs file");
    int version = head.readInt();
    if (version != VERSION) throw new IOException("version " + version);
    byte[] body = bytes(head);
    CRC32 crc = new CRC32();
    crc.update(body);
    if (head.readLong() != crc.getValue()) throw new IOException("checksum");
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
    if (!pkg.equals(string(in))) throw new IOException("another package's jobs");
    List<Saved> jobs = new ArrayList<>();
    for (int n = in.readInt(); n > 0; n--) {
      Saved s = job(pkg, in);
      if (s != null) jobs.add(s);
    }
    return jobs;
  }

  /** Without those whose service this version of the app no longer declares. */
  private static List<Saved> usable(String pkg, List<Saved> jobs) {
    PackageManager pm = RuntimeEnvironment.systemContext.getPackageManager();
    List<Saved> out = new ArrayList<>();
    for (Saved s : jobs) {
      try {
        pm.getServiceInfo(s.job().getService(), 0);
        out.add(s);
      } catch (PackageManager.NameNotFoundException e) {
        System.err.println("[apksim] persisted job " + s.job().getId() + " dropped: no service " + s.job().getService().getClassName());
      }
    }
    return out;
  }

  private static byte[] record(Saved s) throws IOException, org.xmlpull.v1.XmlPullParserException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    JobInfo j = s.job();
    optional(out, s.namespace());
    out.writeInt(j.getId());
    string(out, j.getService().getClassName());
    out.writeInt(j.getPriority());
    out.writeInt(j.getBias());
    out.writeInt(j.getFlags());
    optional(out, j.getTraceTag());
    Set<String> tags = j.getDebugTags();
    out.writeInt(tags.size());
    for (String tag : tags) string(out, tag);
    NetworkRequest net = j.getRequiredNetwork();
    out.writeBoolean(net != null);
    if (net != null) {
      ints(out, net.getCapabilities());
      ints(out, net.getForbiddenCapabilities());
      ints(out, net.getTransportTypes());
      out.writeLong(j.getEstimatedNetworkDownloadBytes());
      out.writeLong(j.getEstimatedNetworkUploadBytes());
      out.writeLong(j.getMinimumNetworkChunkBytes());
    }
    out.writeBoolean(j.isRequireDeviceIdle());
    out.writeBoolean(j.isRequireCharging());
    out.writeBoolean(j.isRequireBatteryNotLow());
    out.writeBoolean(j.isRequireStorageNotLow());
    out.writeBoolean(j.isPeriodic());
    if (j.isPeriodic()) {
      out.writeLong(j.getIntervalMillis());
      out.writeLong(j.getFlexMillis());
    }
    out.writeLong(s.earliest());
    out.writeLong(s.latest());
    out.writeLong(j.getInitialBackoffMillis());
    out.writeInt(j.getBackoffPolicy());
    bundle(out, j.getExtras());
    out.writeInt(s.work().size());
    for (JobWorkItem w : s.work()) {
      out.writeInt(w.getDeliveryCount());
      out.writeLong(w.getEstimatedNetworkDownloadBytes());
      out.writeLong(w.getEstimatedNetworkUploadBytes());
      out.writeLong(w.getMinimumNetworkChunkBytes());
      bundle(out, w.getExtras());
    }
    return bytes.toByteArray();
  }

  private static Saved job(String pkg, DataInputStream in) throws IOException {
    String namespace = optional(in);
    int id = in.readInt();
    JobInfo.Builder b = new JobInfo.Builder(id, new ComponentName(pkg, string(in))).setPersisted(true);
    b.setPriority(in.readInt());
    b.setBias(in.readInt());
    b.setFlags(in.readInt());
    String trace = optional(in);
    if (trace != null) b.setTraceTag(trace);
    Set<String> tags = new LinkedHashSet<>();
    for (int n = in.readInt(); n > 0; n--) tags.add(string(in));
    if (!tags.isEmpty()) b.addDebugTags(tags);
    if (in.readBoolean()) {
      NetworkRequest.Builder net = new NetworkRequest.Builder().clearCapabilities();
      for (int c : ints(in)) net.addCapability(c);
      for (int c : ints(in)) net.addForbiddenCapability(c);
      for (int t : ints(in)) net.addTransportType(t);
      b.setRequiredNetwork(net.build());
      b.setEstimatedNetworkBytes(in.readLong(), in.readLong());
      b.setMinimumNetworkChunkBytes(in.readLong());
    }
    b.setRequiresDeviceIdle(in.readBoolean());
    b.setRequiresCharging(in.readBoolean());
    b.setRequiresBatteryNotLow(in.readBoolean());
    b.setRequiresStorageNotLow(in.readBoolean());
    boolean periodic = in.readBoolean();
    long interval = periodic ? in.readLong() : 0;
    long flex = periodic ? in.readLong() : 0;
    long earliest = in.readLong();
    long latest = in.readLong();
    long now = SimClock.currentTimeMillis();
    if (periodic) {
      b.setPeriodic(interval, flex);
      // A clock set back since: no later than a period from now. A job waiting to be retried has no latest time
      // (Long.MAX_VALUE), and JobStore moves that one too.
      long last = ShadowSimJobScheduler.after(ShadowSimJobScheduler.after(now, interval), flex);
      if (latest > last) {
        latest = last;
        earliest = latest - flex;
      }
    } else {
      if (earliest > 0) b.setMinimumLatency(Math.max(earliest - now, 0));
      if (latest != Long.MAX_VALUE) b.setOverrideDeadline(Math.max(latest - now, 0));
    }
    long backoff = in.readLong();
    int policy = in.readInt();
    if (backoff != JobInfo.DEFAULT_INITIAL_BACKOFF_MILLIS || policy != JobInfo.DEFAULT_BACKOFF_POLICY) {
      b.setBackoffCriteria(backoff, policy);
    }
    b.setExtras(bundle(in));
    List<JobWorkItem> work = new ArrayList<>();
    for (int n = in.readInt(); n > 0; n--) {
      int deliveries = in.readInt();
      JobWorkItem.Builder w = new JobWorkItem.Builder();
      w.setEstimatedNetworkBytes(in.readLong(), in.readLong());
      w.setMinimumNetworkChunkBytes(in.readLong());
      JobWorkItem item = w.setExtras(bundle(in)).build();
      for (int i = 0; i < deliveries; i++) item.bumpDeliveryCount();
      work.add(item);
    }
    // Without the checks of build(), as JobStore: a deadline that has passed would fail them.
    // A job this version refuses is skipped and the rest are kept.
    try {
      return new Saved(namespace, b.build(false, false, false, false), earliest, latest, work);
    } catch (IllegalArgumentException e) {
      System.err.println("[apksim] persisted job " + id + " dropped: " + e.getMessage());
      return null;
    }
  }

  private static void string(DataOutputStream out, String s) throws IOException {
    byte[] b = s.getBytes(StandardCharsets.UTF_8);
    out.writeInt(b.length);
    out.write(b);
  }

  private static byte[] bytes(DataInputStream in) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > in.available()) throw new IOException("cut short");
    return in.readNBytes(n);
  }

  private static String string(DataInputStream in) throws IOException {
    return new String(bytes(in), StandardCharsets.UTF_8);
  }

  private static void optional(DataOutputStream out, String s) throws IOException {
    out.writeBoolean(s != null);
    if (s != null) string(out, s);
  }

  private static String optional(DataInputStream in) throws IOException {
    return in.readBoolean() ? string(in) : null;
  }

  private static void ints(DataOutputStream out, int[] values) throws IOException {
    out.writeInt(values.length);
    for (int v : values) out.writeInt(v);
  }

  private static int[] ints(DataInputStream in) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > in.available() / 4) throw new IOException("cut short");
    int[] out = new int[n];
    for (int i = 0; i < n; i++) out[i] = in.readInt();
    return out;
  }

  private static void bundle(DataOutputStream out, PersistableBundle b) throws IOException, org.xmlpull.v1.XmlPullParserException {
    ByteArrayOutputStream xml = new ByteArrayOutputStream();
    b.writeToStream(xml);
    out.writeInt(xml.size());
    xml.writeTo(out);
  }

  private static PersistableBundle bundle(DataInputStream in) throws IOException {
    return PersistableBundle.readFromStream(new ByteArrayInputStream(bytes(in)));
  }
}
