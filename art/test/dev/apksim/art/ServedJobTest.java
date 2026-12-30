package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A job served for another process of the app, stopped before its start has returned. The run is registered before it has
 * parameters, so a stop in between (a turn of the main looper from inside onStartJob) must wait for them.
 */
public final class ServedJobTest {
  private static final String PACKAGE = "dev.apksim.processes";

  private static void expect(Object expected, Object actual) {
    if (!java.util.Objects.equals(expected, actual)) throw new AssertionError("expected " + expected + ", got " + actual);
  }

  private static Object field(Class<?> owner, Object self, String name) throws Exception {
    var f = owner.getDeclaredField(name);
    f.setAccessible(true);
    return f.get(self);
  }

  public static void main(String[] args) throws Exception {
    Path path = Path.of("testapks", "process-fixture", "process-fixture.apk");
    Apk apk = Apk.read(path);
    var manifest = apk.manifest();
    Vm vm = new Vm(apk.files(), manifest.packageName());
    vm.resources.configure(path, "en-US");
    Framework f = vm.framework;
    f.manifest = manifest;
    ArtProcesses processes = ArtProcesses.createHub(vm, path, List.of());
    vm.processes = processes;
    f.application(manifest.application());

    // The default process's side of the run: it hears how the run ended.
    CountDownLatch ended = new CountDownLatch(1);
    AtomicInteger success = new AtomicInteger(-1);
    int endedCode = (int) field(ArtProcesses.class, null, "ENDED");
    Class<?> served = Class.forName(ArtProcesses.class.getName() + "$Served");
    Object engine = Proxy.newProxyInstance(served.getClassLoader(), new Class<?>[] {served}, (proxy, method, a) -> {
      if (!method.getName().equals("call")) return method.invoke(ended, a);
      if ((int) a[0] == endedCode) {
        Parcels data = (Parcels) a[1];
        data.readInt(); // the run
        success.set(data.readInt());
        ended.countDown();
      }
      return null;
    });
    var binder = ArtProcesses.class.getDeclaredMethod("binder", served);
    binder.setAccessible(true);
    Obj node = (Obj) binder.invoke(processes, engine);

    Class<?> clientType = Class.forName(ArtProcesses.class.getName() + "$Client");
    var newClient = clientType.getDeclaredConstructor(Obj.class, int.class);
    newClient.setAccessible(true);
    Object client = newClient.newInstance(node, 1);
    Class<?> jobType = Class.forName(ArtProcesses.class.getName() + "$ServedJob");
    var newJob = jobType.getDeclaredConstructor(ArtProcesses.class, clientType);
    newJob.setAccessible(true);
    Object run = newJob.newInstance(processes, client);

    Obj extras = vm.construct("Landroid/os/PersistableBundle;");
    vm.call(extras, "putString", "(Ljava/lang/String;Ljava/lang/String;)V", "text", "original"); // it stays running
    Obj builder = vm.construct(Jobs.BUILDER, "(ILandroid/content/ComponentName;)V", 7,
        Component.peer(new Component(PACKAGE, PACKAGE + ".RemoteJob")));
    vm.call(builder, "setExtras", "(Landroid/os/PersistableBundle;)" + Jobs.BUILDER, extras);
    Obj info = (Obj) vm.call(builder, "build", "()" + Jobs.INFO);

    // The order under test: registered, then the stop, then the parameters.
    @SuppressWarnings("unchecked")
    Map<Object, Object> running = (Map<Object, Object>) field(ArtProcesses.class, processes, "servedJobs");
    running.put(client, run);
    var stop = jobType.getDeclaredMethod("stop", int.class);
    stop.setAccessible(true);
    stop.invoke(run, Jobs.CANCELLED);
    var start = jobType.getDeclaredMethod("start", Obj.class, String.class, Jobs.Triggered.class);
    start.setAccessible(true);
    start.invoke(run, info, null, new Jobs.Triggered(List.of(), 0));

    expect(true, ended.await(10, TimeUnit.SECONDS));
    expect(1, success.get()); // a cancelled run is not retried
    expect(0, running.size());
    processes.close();
    System.out.println("served job checks passed");
  }
}
