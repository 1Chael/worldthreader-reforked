package no2.worldthreader.common.thread;

import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.ReportedException;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import no2.worldthreader.WorldThreaderMod;
import no2.worldthreader.common.ServerWorldTicking;
import no2.worldthreader.common.WorldThreaderTickPhase;
import no2.worldthreader.common.interdimensional.InterdimensionalEntityInfo;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.common.mixin_support.interfaces.ServerWorldExtended;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Phaser;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static no2.worldthreader.init.ModGameRules.INITIAL_FALSE;

public class WorldThreadingManager implements ExclusiveAccess.Ownership {

	/**
	 * Per-server debug flag. Set through `/worldthreader debug`, saved for next start, read by
	 * dimension threads, hence
	 * {@code volatile}. Deliberately not static: a restarted integrated server or several server
	 * instances must not share debug state.
	 */
	private volatile boolean debug = INITIAL_FALSE;
	private volatile DebugLevel debugLevel = DebugLevel.BASIC;
	private volatile long debugFolderCapBytes = 20L * 1024 * 1024;
	// DETAIL only: source -> [count, waitMs, reentrantCount]; minute window pruned on read.
	private final java.util.concurrent.ConcurrentHashMap<String, long[]> detailSources = new java.util.concurrent.ConcurrentHashMap<>();

	private final MinecraftServer server;
	private final Thread serverThread;
	private final Phaser tickBarrier;
	private final Phaser withinTickBarrier;
	private final WorldThreadSet worldThreadSet;
	private final java.util.Map<Thread, WorldThreadProgress> progressByThread = new java.util.concurrent.ConcurrentHashMap<>();
	private final java.util.Map<Thread, DimensionStats> statsByThread = new ConcurrentHashMap<>();
	private final java.util.Map<Thread, TickTiming> tickTimingByThread = new ConcurrentHashMap<>();
	private final RollingWindow mainWaitingForWorldThreads = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
	private final RollingWindow mainOwnWork = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
	private volatile StallWatchdog watchdog;
	private volatile java.nio.file.Path lastStallReportPath;
	private volatile long watchdogThresholdNanos = 15_000_000_000L;


	// Exclusive-access protocol delegated to no-Minecraft-type ExclusiveAccess (manager delegates; scoreboard + Fix A/B intact).
	private final ExclusiveAccess exclusiveAccess;

	// Read-only per-world-thread health for stall + crash reports. No new locks.
	private final java.util.Map<Thread, WorldThreadHealth> healthByThread = new ConcurrentHashMap<>();

	private boolean isMultiThreadedPhase = false;
	private volatile boolean mainThreadIdleOrPaused = true; // written outside tick; read by sliced barrier + watchdog
	private CrashReport crashReport;
	private volatile long barrierWaitTimeoutNanos = 60_000_000_000L; // default 60s
	// Debug-only, once/minute metric summary. No per-tick allocation.
	private final java.util.concurrent.atomic.AtomicLong lastMetricsSummaryNanos =
			new java.util.concurrent.atomic.AtomicLong(System.nanoTime());

    public final Object2ReferenceOpenHashMap<UUID, PlayerInfo> lastPlayerInfos = new Object2ReferenceOpenHashMap<>();
    private InterdimensionalEntityInfo interdimensionalEntityInfo;


    public WorldThreadingManager(MinecraftServer server) {
		WorldThreaderMod.initializeBeforeThreading(server);

		this.server = server;
		this.serverThread = server.getRunningThread();
		this.tickBarrier = new Phaser();
		this.withinTickBarrier = new Phaser();
		this.tickBarrier.register();

		this.worldThreadSet = new WorldThreadSet();

		Iterable<ServerLevel> worlds = this.server.getAllLevels();
		for (ServerLevel world : worlds) {
			ThreadOwnedObject[] worldThreadOwned = {((ThreadOwnedObject) world), (ThreadOwnedObject) world.getChunkSource()};
			Thread worldThread = new Thread(() -> ServerWorldTicking.runWorldThread(server, this, world, worldThreadOwned));
			ThreadHelper.setWorldThreadName(worldThread, world);
			// A dead world thread must not leave the main thread parked in a barrier
			// until the watchdog fires. Report + drive existing crash path immediately.
			worldThread.setUncaughtExceptionHandler((t, e) -> {
				try {
					WorldThreaderMod.LOGGER.error("Worldthreader world thread '{}' died", t.getName(), e);
				} catch (Throwable ignored) {}
				try {
					this.handleCrash(net.minecraft.CrashReport.forThrowable(e, "Worldthreader world thread died: " + t.getName()));
				} catch (Throwable ignored) {
					// crash path must not throw from an uncaught handler
				}
			});
			this.worldThreadSet.register(worldThread, world.dimension(), worldThreadOwned);
			this.progressByThread.put(worldThread, new WorldThreadProgress(worldThread));
			String dimension = world.dimension().identifier().toString();
			this.statsByThread.put(worldThread, new DimensionStats(dimension, worldThread.getName()));
			this.tickTimingByThread.put(worldThread, new TickTiming());
			this.healthByThread.put(worldThread,
					new WorldThreadHealth(worldThread.getName(), world.dimension().identifier().toString(),
							WorldThreadHealth.State.RUNNING, null));
			this.tickBarrier.register();
			this.withinTickBarrier.register();
		}
		// Safe publication (R-01 + startup NPE fix): assign EVERY field a world
		// thread can read, including `exclusiveAccess`, BEFORE starting any thread.
		// `this` escapes into ExclusiveAccess.Ownership here, but ExclusiveAccess
		// does not call back during construction, and no thread is started yet.
		this.exclusiveAccess = new ExclusiveAccess(
				this::numberOfLevels, this::isWorldThread, this::isParticipant, this,
				message -> WorldThreaderMod.LOGGER.info(message));
		// Low-overhead, report-only stall watchdog. No behavior change on a healthy server.
		try {
			java.nio.file.Path crashReports = this.server.getServerDirectory().resolve("debug").resolve("worldthreader");
			this.startWatchdog(this.watchdogThresholdNanos, 1000L, crashReports);
		} catch (Throwable ignored) {
			// watchdog must never affect gameplay
		}
		// Start only after every registration AND every field assignment above,
		// so a world thread never observes a partially constructed manager (R-01).
		// `startAll()` is the LAST statement of the constructor (safe-publication point).
		this.worldThreadSet.startAll();
	}

	private void maybeMetricsSummary() {
		if (!this.debug) return;
		final long period = 60_000_000_000L;
		long now = System.nanoTime();
		long last = this.lastMetricsSummaryNanos.get();
		if (now - last < period) return;
		if (!this.lastMetricsSummaryNanos.compareAndSet(last, now)) return;
		WorldThreaderMod.LOGGER.info("Worldthreader metrics 60s\n{}", statsReport(null));
	}

	/** Called only by owning world thread; no allocation. */
	public void statsBeginTick(Thread thread) {
		TickTiming timing = this.tickTimingByThread.get(thread);
		if (timing == null) return;
		timing.reset();
		timing.startedNanos = System.nanoTime();
		timing.cpuStartedNanos = currentThreadCpuNanos(thread);
	}

	/** Completes one tick. Compute excludes barrier waits. */
	public void statsEndTick(Thread thread) {
		TickTiming timing = this.tickTimingByThread.get(thread);
		if (timing == null || timing.startedNanos <= 0L) return;
		long totalNanos = Math.max(0L, System.nanoTime() - timing.startedNanos);
		long cpuNanos = Math.max(0L, currentThreadCpuNanos(thread) - timing.cpuStartedNanos);
		long exclusiveWaitNanos = Math.max(0L, timing.exclusiveWaitNanos);
		long exclusiveHoldNanos = Math.max(0L, timing.exclusiveHoldNanos);
		DimensionStats stats = this.statsByThread.get(thread);
		if (stats != null) stats.recordTickDetailed(totalNanos, cpuNanos, timing.barrierPointNanos, exclusiveWaitNanos, exclusiveHoldNanos);
		timing.reset();
	}

	public void statsCancelTick(Thread thread) { TickTiming t=this.tickTimingByThread.get(thread); if(t!=null)t.reset(); }

	private void addBarrierWait(Thread thread, long nanos) {
		addBarrierWait(thread, nanos, false);
	}

	private void addBarrierWait(Thread thread, long nanos, boolean withinTick) {
		TickTiming timing = this.tickTimingByThread.get(thread);
		if (timing == null || nanos <= 0) return;
		timing.barrierWaitNanos += nanos;
		if (withinTick && timing.startedNanos > 0L) {
			int idx = Math.min(timing.barrierPointIndex++, DimensionStats.BARRIER_POINT_COUNT - 1);
			timing.barrierPointNanos[idx] += nanos;
		}
	}

	private void addExclusiveWait(Thread thread, long nanos) {
		TickTiming timing = this.tickTimingByThread.get(thread);
		if (timing != null && nanos > 0) timing.exclusiveWaitNanos += nanos;
	}

	public java.util.List<DimensionStats.Snapshot> statsSnapshot() {
		java.util.List<DimensionStats.Snapshot> snapshots = new java.util.ArrayList<>(this.statsByThread.size());
		long now = System.nanoTime();
		for (java.util.Map.Entry<Thread, DimensionStats> entry : this.statsByThread.entrySet()) {
			WorldThreadProgress progress = this.progressByThread.get(entry.getKey());
			String phase = progress == null ? "UNKNOWN" : progress.phase();
			long sinceProgress = progress == null ? 0L : Math.max(0L, now - progress.lastProgressNanos());
			snapshots.add(entry.getValue().snapshot(phase, sinceProgress));
		}
		return snapshots;
	}

	public DimensionStatsRenderer.MainSnapshot mainStatsSnapshot() {
		return new DimensionStatsRenderer.MainSnapshot(this.mainWaitingForWorldThreads.snapshot(), this.mainOwnWork.snapshot());
	}

	/** Called only by main server thread; no allocation. */
	public void recordMainTick(long waitingNanos, long ownWorkNanos) {
		this.mainWaitingForWorldThreads.add(Math.max(0L, waitingNanos));
		this.mainOwnWork.add(Math.max(0L, ownWorkNanos));
	}

	public String statsReport(String dimension) {
		return DimensionStatsRenderer.render(statsSnapshot(), mainStatsSnapshot(), dimension, sampleCoresBusy());
	}

	private final Object coresBusyLock = new Object();
	private final java.util.Map<Thread, Long> lastCpuNanosByThread = new java.util.concurrent.ConcurrentHashMap<>();
	private volatile long lastCoresBusySampleNanos;

	/** Average cores busy from thread CPU time since the previous stats sample; -1 on first sample. Command/watchdog thread only. */
	public double sampleCoresBusy() {
		try {
			var bean = java.lang.management.ManagementFactory.getThreadMXBean();
			long now = System.nanoTime();
			long totalDelta = 0L;
			java.util.List<Thread> threads = new java.util.ArrayList<>(this.statsByThread.keySet());
			if (this.serverThread != null) threads.add(this.serverThread);
			synchronized (this.coresBusyLock) {
				long lastSample = this.lastCoresBusySampleNanos;
				for (Thread t : threads) {
					long cpu = bean.getThreadCpuTime(t.getId());
					if (cpu < 0L) continue;
					Long prev = this.lastCpuNanosByThread.put(t, cpu);
					if (prev != null && lastSample > 0L && cpu >= prev) totalDelta += cpu - prev;
				}
				this.lastCoresBusySampleNanos = now;
				if (lastSample <= 0L || now <= lastSample) return -1.0D;
				return (double) totalDelta / (double) (now - lastSample);
			}
		} catch (Throwable ignored) {
			return -1.0D;
		}
	}

	public void resetStats() {
		for (DimensionStats stats : this.statsByThread.values()) stats.reset();
		this.mainWaitingForWorldThreads.reset(); this.mainOwnWork.reset();
	}

	private static final class TickTiming {
		long startedNanos; long cpuStartedNanos; long barrierWaitNanos; long exclusiveWaitNanos; long exclusiveHoldNanos; long exclusiveAcquiredNanos;
		final long[] barrierPointNanos = new long[DimensionStats.BARRIER_POINT_COUNT];
		int barrierPointIndex;
		void reset() { this.startedNanos=0; this.cpuStartedNanos=0; this.barrierWaitNanos=0; this.exclusiveWaitNanos=0; this.exclusiveHoldNanos=0; this.exclusiveAcquiredNanos=0; java.util.Arrays.fill(this.barrierPointNanos, 0L); this.barrierPointIndex=0; }
	}

	private static final java.lang.management.ThreadMXBean TICK_CPU_BEAN = java.lang.management.ManagementFactory.getThreadMXBean();

	private static long currentThreadCpuNanos(Thread thread) {
		try { long v = TICK_CPU_BEAN.getThreadCpuTime(thread.getId()); return Math.max(0L, v); } catch (Throwable ignored) { return 0L; }
	}

	public void worldthreader$markRunning(Thread t, String dimension) {
		if (this.healthByThread.containsKey(t)) {
			this.healthByThread.put(t, new WorldThreadHealth(t.getName(), dimension, WorldThreadHealth.State.RUNNING, null));
		}
	}

	public void worldthreader$markFailed(Thread t, Throwable e) {
		WorldThreadHealth old = this.healthByThread.get(t);
		if (old != null && old.state() != WorldThreadHealth.State.FAILED) {
			String lastException = e == null ? "unknown" : e.getClass().getName()
					+ (e.getMessage() == null ? "" : ": " + e.getMessage());
			this.healthByThread.put(t, new WorldThreadHealth(old.threadName(), old.dimension(),
					WorldThreadHealth.State.FAILED, lastException));
		}
	}

	public void worldthreader$markTerminated(Thread t) {
		WorldThreadHealth old = this.healthByThread.get(t);
		if (old != null && old.state() != WorldThreadHealth.State.FAILED) {
			this.healthByThread.put(t, new WorldThreadHealth(old.threadName(), old.dimension(),
					WorldThreadHealth.State.TERMINATED, old.lastException()));
		}
	}

	public java.util.List<WorldThreadHealth> worldthreader$health() {
		return java.util.List.copyOf(this.healthByThread.values());
	}

	public String worldthreader$healthReport() {
		StringBuilder sb = new StringBuilder(256);
		for (WorldThreadHealth h : this.worldthreader$health()) {
			sb.append("  ").append(h.threadName()).append(" dimension=").append(h.dimension())
					.append(" state=").append(h.state());
			if (h.lastException() != null) sb.append(" lastException=").append(h.lastException());
			sb.append('\n');
		}
		return sb.toString();
	}

	/** Per-thread progress; no locks, no allocation. No-op on non-world threads. */
	public void worldthreader$touch(String phase) {
		WorldThreadProgress progress = this.progressByThread.get(Thread.currentThread());
		if (progress != null) {
			progress.touch(phase);
		}
	}

	/** Barrier progress; no locks, no allocation. No-op on non-world threads. */
	public void worldthreader$touchBarrier(String phase, boolean startOfTick) {
		WorldThreadProgress progress = this.progressByThread.get(Thread.currentThread());
		if (progress != null) progress.touchBarrier(phase, startOfTick);
	}

	public void startWatchdog(long thresholdNanos, long pollMillis, java.nio.file.Path crashReportsDir) {
		if (this.watchdog != null) {
			return;
		}
		this.watchdogThresholdNanos = Math.max(1L, thresholdNanos);
		try {
			java.nio.file.Files.createDirectories(crashReportsDir);
		} catch (Exception ignored) {
		}
		DiagLog diagLog = new DiagLog(crashReportsDir.resolve("diag.log"), DiagLog.DEFAULT_MAX_BYTES,
				DebugLogFiles.header("diag", BuildInfo.COMMIT));
		java.util.function.Consumer<String> diagSink = (line) -> {
			if (this.debugLevel != DebugLevel.OFF) diagLog.write(line);
			DebugLogFiles.pruneFolder(crashReportsDir, this.debugFolderCapBytes, crashReportsDir.resolve("diag.log"));
		};
		this.watchdog = new StallWatchdog(this::watchdogSnapshot, (report) -> {
			try {
				String type = report.contains("bounded wait") ? "bounded-wait" : "stall";
				String full = report + "\n\n=== Worldthreader per-dimension stats ===\n" + statsReport(null)
						+ debugDetailReport() + eventRingsReport();
				java.nio.file.Path out = DebugLogFiles.writeIncident(crashReportsDir.resolve("incidents"), type, full, 10,
						this.debugFolderCapBytes, DebugLogFiles.header("incident type=" + type, BuildInfo.COMMIT));
				if (out != null) this.lastStallReportPath = out;
				String firstThread = "unknown"; long noProgressSec = thresholdNanos / 1_000_000_000L;
				for (WorldThreadProgress prog : watchdogSnapshot().threads()) {
					if (prog.lastProgressNanos() <= System.nanoTime() - thresholdNanos
							&& !prog.thread().getState().equals(Thread.State.TERMINATED)) {
						firstThread = prog.thread().getName();
						noProgressSec = (System.nanoTime() - prog.lastProgressNanos()) / 1_000_000_000L; break;
					}
				}
				WorldThreaderMod.LOGGER.warn("Worldthreader stall: " + firstThread + " no progress "
						+ noProgressSec + "s, report: " + out);
			} catch (Exception ignored) {
				// watchdog must never affect gameplay
			}
		}, thresholdNanos, pollMillis, diagSink,
				() -> this.exclusiveAccess == null ? null : this.exclusiveAccess.slowSnapshot());
		this.watchdog.setDebugLevelSupplier(() -> this.debugLevel);
		this.watchdog.setRequesterWaitSupplier(() -> this.exclusiveAccess == null ? 0L : this.exclusiveAccess.currentRequesterWaitNanos());
		this.watchdog.start();
	}

	/** Keeps only the newest {@code keep} stall reports. Watchdog thread only; best-effort. */
	private static void pruneStallReports(java.nio.file.Path dir, int keep) {
		try (var stream = java.nio.file.Files.list(dir)) {
			java.util.List<java.nio.file.Path> reports = stream
					.filter(p -> p.getFileName().toString().startsWith("worldthreader_reforked-stall-")
							&& p.getFileName().toString().endsWith(".txt"))
					.sorted((a, b) -> Long.compare(lastModifiedQuietly(b), lastModifiedQuietly(a)))
					.toList();
			for (int i = keep; i < reports.size(); i++) {
				try { java.nio.file.Files.deleteIfExists(reports.get(i)); } catch (Exception ignored) { }
			}
		} catch (Exception ignored) {
		}
	}

	private static long lastModifiedQuietly(java.nio.file.Path path) {
		try {
			return java.nio.file.Files.getLastModifiedTime(path).toMillis();
		} catch (Exception ignored) {
			return 0L;
		}
	}

	public long watchdogThresholdNanos() { return this.watchdogThresholdNanos; }
	public String lastStallReportPath() { return this.lastStallReportPath == null ? null : this.lastStallReportPath.toString(); }

	public void setWatchdogThresholdSeconds(long seconds) {
		long safeSeconds = Math.max(1L, seconds);
		this.watchdogThresholdNanos = safeSeconds * 1_000_000_000L;
		StallWatchdog w = this.watchdog;
		if (w != null) w.setThresholdNanos(this.watchdogThresholdNanos);
	}

	public void stopWatchdog() {
		StallWatchdog w = this.watchdog;
		if (w != null) {
			w.stop();
			this.watchdog = null;
		}
	}

	private StallWatchdog.Snapshot watchdogSnapshot() {
		return new StallWatchdog.Snapshot(
				new java.util.ArrayList<>(this.progressByThread.values()),
				phaserSnapshot("tickBarrier", this.tickBarrier),
				phaserSnapshot("withinTickBarrier", this.withinTickBarrier),
				new StallWatchdog.ExclusiveState(
						String.valueOf(this.exclusiveAccess.exclusiveHolder()),
						this.exclusiveAccess.threadsRequestingExclusiveWorldAccess(),
						this.exclusiveAccess.yieldingPermits(),
						this.exclusiveAccess.reacquirePermits(),
						holderNotParticipant(),
						formatCurrentHolderStack()),
				this.worldthreader$health(), this.mainThreadIdleOrPaused);
	}

	private void recordDetailSource(Thread thread, long waitNanos, boolean reentrant) {
		try {
			String source = detailCaller(thread);
			String dim = healthByThread.containsKey(thread) ? healthByThread.get(thread).dimension() : roleOf(thread);
			String key = source + " dim=" + dim;
			long[] a = detailSources.computeIfAbsent(key, k -> new long[3]);
			synchronized (a) { a[0]++; a[1] += waitNanos / 1_000_000L; if (reentrant) a[2]++; }
		} catch (Throwable ignored) {}
	}

	private String roleOf(Thread t) {
		if (t == this.serverThread) return "main";
		return isParticipant(t) ? "participant" : "non-participant";
	}

	private static String detailCaller(Thread thread) {
		for (StackTraceElement f : Thread.currentThread().getStackTrace()) {
			String cn = f.getClassName();
			if (cn.startsWith("no2.worldthreader.") || cn.startsWith("java.")) continue;
			int dot = cn.lastIndexOf('.');
			String modClass = dot >= 0 ? cn.substring(0, dot) : cn;
			return modClass + "." + f.getMethodName();
		}
		return "unknown";
	}

	public String debugDetailReport() {
		if (this.debugLevel != DebugLevel.DETAIL || detailSources.isEmpty()) return "";
		var rows = new java.util.ArrayList<java.util.Map.Entry<String, long[]>>(detailSources.entrySet());
		rows.sort((a, b) -> {
			synchronized (a.getValue()) { synchronized (b.getValue()) { return Long.compare(b.getValue()[1], a.getValue()[1]); } }
		});
		StringBuilder sb = new StringBuilder(512);
		sb.append("\n=== exclusive-access sources (detail, top 10 by wait) ===\n");
		for (int i = 0; i < Math.min(10, rows.size()); i++) {
			var e = rows.get(i); long[] a = e.getValue();
			synchronized (a) { sb.append("  ").append(e.getKey()).append(" count=").append(a[0]).append(" waitMs=").append(a[1]).append(" reentrant=").append(a[2]).append('\n'); }
		}
		return sb.toString();
	}

	private String eventRingsReport() {
		StringBuilder sb = new StringBuilder(4096);
		sb.append("\n=== per-thread event rings (last 512) ===\n");
		for (var p : progressByThread.values()) {
			sb.append("-- ").append(p.thread().getName()).append(" --\n");
			for (String ev : p.eventRingSnapshot()) sb.append("  ").append(ev).append('\n');
		}
		return sb.toString();
	}

	private boolean holderNotParticipant() {
		Thread holder = this.exclusiveAccess.exclusiveHolder();
		return holder != null && !isParticipant(holder);
	}

	private String formatCurrentHolderStack() {
		try {
			Thread holder = this.exclusiveAccess.exclusiveHolder();
			String source = this.exclusiveAccess.acquisitionSource();
			StringBuilder sb = new StringBuilder(512);
			sb.append("source=").append(source == null ? "unknown" : source);
			if (holder != null) {
				String frames = StallWatchdog.formatFrames(holder.getStackTrace(), 32);
				if (!frames.isEmpty()) sb.append(System.lineSeparator()).append(frames);
			}
			return sb.toString();
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static StallWatchdog.BarrierState phaserSnapshot(String name, Phaser phaser) {
		return new StallWatchdog.BarrierState(name, phaser.getPhase(), phaser.getRegisteredParties(),
				phaser.getArrivedParties(), phaser.getUnarrivedParties(), phaser.isTerminated());
	}

	public int numberOfLevels() {
		return this.worldThreadSet.size();
	}

	public boolean isDebug() {
		return this.debugLevel != null && this.debugLevel.atLeast(DebugLevel.DETAIL);
	}

	public DebugLevel debugLevel() { return this.debugLevel == null ? DebugLevel.BASIC : this.debugLevel; }

	public void setDebugLevel(DebugLevel level) {
		this.debugLevel = level == null ? DebugLevel.BASIC : level;
		this.debug = this.debugLevel == DebugLevel.DETAIL;
	}

	public void setDebugFolderCapMb(int mb) {
		this.debugFolderCapBytes = Math.max(1, mb) * 1024L * 1024L;
	}

	public long debugFolderCapBytes() { return this.debugFolderCapBytes; }

	public void setDebug(boolean debug) {
		setDebugLevel(DebugLevel.fromLegacyBoolean(debug));
	}

	/**
	 * Reads the debug flag of the server that owns {@code level}. There is no shared static flag,
	 * so two server instances (or a restarted integrated server) keep independent state.
	 */
	public static boolean isDebugging(ServerLevel level) {
		return level.getServer() != null
				&& ((MinecraftServerExtended) level.getServer()).worldthreader$getThreadingManager() instanceof WorldThreadingManager manager
				&& manager.isDebug();
	}

	public static void ensureExclusiveScoreboardAccess(MinecraftServer server) {
		WorldThreadingManager worldThreadingManager = ((MinecraftServerExtended) server).worldthreader$getThreadingManager();
		if (worldThreadingManager != null && worldThreadingManager.isMultiThreadedPhase()) {
			// Scoreboard diagnostics (NO behavior change; scoreboard exclusivity unchanged).
			// When a NON-participant takes exclusive access through the scoreboard path, log ONE
			// rate-limited warning with caller stack; cheap acquisition source is recorded by waitForExclusiveWorldAccess; holder stack is read current at stall-report time. If this path is ever the leak,
			// the next report names it. NOT auto-disabling anything; NOT converting hang->exception.
			Thread current = Thread.currentThread();
			if (!worldThreadingManager.isParticipant(current)) {
				String caller;
				try {
					StackTraceElement[] stack = current.getStackTrace();
					caller = stack.length > 2 ? stack[2].toString() : "unknown";
					if (worldThreader$scoreboardNonParticipantWarned.add(caller + '@' + current.getName())) {
						StringBuilder sb = new StringBuilder(512);
						sb.append("Worldthreader scoreboard diagnostic: NON-participant thread '").append(current.getName())
								.append("' called ensureExclusiveScoreboardAccess; taking exclusive access anyway (scoreboard behavior UNCHANGED). ")
								.append("A thread that can never reach a release point would leak; acquisition source recorded; holder current stack read at stall report. caller=")
								.append(caller);
						for (StackTraceElement e : stack) sb.append(System.lineSeparator()).append("    at ").append(e);
						WorldThreaderMod.LOGGER.warn(sb.toString());
					}
				} catch (Throwable ignored) {
					// diagnostics must never change behavior
				}
			}
            worldThreadingManager.waitForExclusiveWorldAccess(false);
        }
	}

	private static final Set<String> worldThreader$scoreboardNonParticipantWarned = ConcurrentHashMap.newKeySet();

	public static void crashIfNoExclusiveScoreboardAccess(MinecraftServer server) {
		if (!hasExclusiveScoreboardAccess(server)) {
			throw new IllegalStateException("Worldthreader: Scoreboard operation requires exclusive scoreboard access!");
        }
	}

	public static boolean hasExclusiveScoreboardAccess(MinecraftServer server) {
		WorldThreadingManager worldThreadingManager = ((MinecraftServerExtended) server).worldthreader$getThreadingManager();
		if (worldThreadingManager != null && worldThreadingManager.isMultiThreadedPhase()) {
			Thread currentThread = Thread.currentThread();
			Thread thread = worldThreadingManager.exclusiveAccess.exclusiveHolder();
			return thread == currentThread;
		}
		return true;
	}

	public static boolean isPlacingReceivedTeleports(ServerLevel newLevel) {
		return isMultithreadingAndCorrectThreadForWorld(newLevel) && ((ServerWorldExtended) newLevel).worldthreader$getTickPhase() == WorldThreaderTickPhase.RECEIVE_TELEPORTS;
	}
	public static boolean isRecoveringTeleports(ServerLevel newLevel) {
		return isMultithreadingAndCorrectThreadForWorld(newLevel) && ((ServerWorldExtended) newLevel).worldthreader$getTickPhase() == WorldThreaderTickPhase.RECOVER_FAILED_TELEPORTS;
	}

	public static WorldThreadingManager get(Level level) {
		if (level instanceof ServerLevel serverLevel) {
			return ((MinecraftServerExtended) serverLevel.getServer()).worldthreader$getThreadingManager();
		}
		throw new IllegalArgumentException("Expected ServerLevel as argument!");
	}

	/**
	 * Copies one field value from old player instance to swapped new instance (vanilla keeps one
	 * instance, so anything not in restoreFrom's copied set is lost on swap unless copied here).
	 * Returns false when the field does not exist; never throws.
	 */
	public static boolean copyEntityField(Object from, Object to, String fieldName) {
		try {
			Class<?> c = from.getClass();
			java.lang.reflect.Field field = null;
			while (c != null && field == null) {
				try { field = c.getDeclaredField(fieldName); } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
			}
			if (field == null) return false;
			field.setAccessible(true);
			Object value = field.get(from);
			Class<?> dc = to.getClass();
			java.lang.reflect.Field dest = null;
			while (dc != null && dest == null) {
				try { dest = dc.getDeclaredField(fieldName); } catch (NoSuchFieldException e) { dc = dc.getSuperclass(); }
			}
			if (dest == null) return false;
			dest.setAccessible(true);
			dest.set(to, value);
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** Null manager (threading inactive) means vanilla behavior: never avoid, never throw. */
	public static boolean shouldAvoidOtherDimensionAccess(ServerLevel level) {
		WorldThreadingManager manager = get(level);
		return manager != null && manager.isMultiThreadedPhase();
	}

	public boolean isMultiThreadedPhase() {
		return this.isMultiThreadedPhase;
	}

	public void setMultiThreadedPhase(boolean value) {
		this.isMultiThreadedPhase = value;
	}

	public void setMainThreadIdleOrPaused(boolean value) { this.mainThreadIdleOrPaused = value; }
	public boolean isMainThreadIdleOrPaused() { return this.mainThreadIdleOrPaused; }

	public boolean isWorldThread(Thread thread) {
		return this.worldThreadSet.isWorldThread(thread);
	}

	/** Fix A: participant = world thread OR main server thread. */
	public boolean isParticipant(Thread thread) {
		return ExclusiveAccessPolicy.isParticipant(
				isWorldThread(thread), thread == this.server.getRunningThread());
	}

    public boolean isWorldThreadOf(ResourceKey<Level> dimension) {
		return this.worldThreadSet.isWorldThreadOf(Thread.currentThread(), dimension);
	}

    public boolean isWorldThreadOf(ServerLevel serverLevel) {
		return this.isWorldThreadOf(serverLevel.dimension());
	}

	public static boolean isAccessibleForOtherThread(ServerLevel world) {
		return Thread.currentThread() != ((ThreadOwnedObject) world).worldthreader$getOwningThread();
	}

	public static boolean hasToAcquireExclusiveAccessBeforeAccessing(ServerLevel world) {
		return ((MinecraftServerExtended) world.getServer()).worldthreader$isTickMultithreaded() && WorldThreadingManager.isAccessibleForOtherThread(world);
	}

	/**
	 * Player-instance swap decision: by the server's latched active-at-start state,
	 * never by tick phase. Inactive (single-threaded) servers keep the vanilla
	 * reused ServerPlayer instance; active mode is unchanged.
	 */
	public static boolean shouldSwapPlayerInstance(Object server) {
		return server instanceof MinecraftServerExtended ext && ext.worldthreader$activeAtStart();
	}

	public static boolean isWrongThreadForWorld(ServerLevel world) {
		WorldThreadingManager worldThreadingManager = ((MinecraftServerExtended) world.getServer()).worldthreader$getThreadingManager();
		return worldThreadingManager != null && worldThreadingManager.isMultiThreadedPhase() && !worldThreadingManager.isWorldThreadOf(world);
	}

	public static boolean isMultithreadingAndCorrectThreadForWorld(ServerLevel world) {
		WorldThreadingManager worldThreadingManager = ((MinecraftServerExtended) world.getServer()).worldthreader$getThreadingManager();
		return worldThreadingManager != null && worldThreadingManager.isMultiThreadedPhase() && worldThreadingManager.isWorldThreadOf(world);
	}

	public void setBarrierWaitTimeoutSeconds(long seconds) {
		long safeSeconds = Math.max(1L, seconds); long timeoutNanos = safeSeconds * 1_000_000_000L;
		this.barrierWaitTimeoutNanos = timeoutNanos;
		try { this.exclusiveAccess.setTimeoutNanos(timeoutNanos); } catch (Throwable ignored) {}
	}
	public long barrierWaitTimeoutNanos() { return this.barrierWaitTimeoutNanos; }

	private void barrierExpired(Phaser phaser, String reason) {
		String which = phaser == this.tickBarrier ? "tickBarrier"
				: phaser == this.withinTickBarrier ? "withinTickBarrier" : "barrier";
		String message = "Worldthreader bounded wait expired " + reason + " at " + which
				+ " after " + (this.barrierWaitTimeoutNanos / 1_000_000_000L) + "s";
		try { if (this.watchdog != null) this.watchdog.reportNow(message); } catch (Throwable ignored) {}
		java.util.concurrent.TimeoutException timeout = new java.util.concurrent.TimeoutException(message);
		this.safeHandleCrash(CrashReport.forThrowable(timeout, "Worldthreader bounded wait expired"), timeout);
		throw new RuntimeException(message, timeout);
	}

	public int tickBarrier() { return tickBarrier(false); }

	public int tickBarrier(boolean startOfTick) {
		return this.barrier(this.tickBarrier, startOfTick);
	}

	public void withinTickBarrier() {
		this.barrier(this.withinTickBarrier, false);
	}

	public boolean shouldKeepTickingThreaded() {
		return ((MinecraftServerExtended) this.server).worldthreader$shouldKeepTickingThreaded();
	}

	public void terminate() {
		terminate(true);
	}

	/** Stop worker protocols without restoring server ownership until every worker has exited. */
	public void terminateForShutdown() {
		terminate(false);
	}

	private void terminate(boolean restoreOwnership) {
		this.tickBarrier.forceTermination();
		this.withinTickBarrier.forceTermination();
		this.exclusiveAccess.terminate(restoreOwnership); // Fix B
		if (restoreOwnership) restoreOwnershipToServerThread();
	}

    /** Wait for terminated dimension workers before recovering their pending transfers. */
    public boolean awaitStoppedWorldThreads(long timeoutMillis) {
        final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        final boolean[] stopped = {true};
        this.worldThreadSet.forEach((thread, level) -> {
            if (thread == Thread.currentThread()) { stopped[0] = false; return; }
            while (thread.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) { stopped[0] = false; break; }
                try {
                    long millis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining);
                    int nanos = (int) (remaining - java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis));
                    thread.join(millis, nanos);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    stopped[0] = false;
                    break;
                }
            }
        });
        if (stopped[0]) restoreOwnershipToServerThread();
        return stopped[0];
    }

	public void threadingSafePoint() {
		this.tryGiveAwayExclusiveWorldAccess();
		if (this.exclusiveAccess.threadsRequestingExclusiveWorldAccess() > 0) {
			this.releaseLevel();
			this.reacquireLevel();
		}
	}

	public void releaseLevel() {
		this.exclusiveAccess.releaseLevel();
		WorldThreadProgress prog = this.progressByThread.get(Thread.currentThread());
		if (prog != null) prog.recordEvent("release", "", Thread.currentThread().getName());
	}

	private void reacquireLevel() {
		this.exclusiveAccess.reacquireLevel();
	}

	/**
	 * Barrier, also includes a safe point, see {@link WorldThreadingManager#threadingSafePoint()}
	 *
	 * @param phaser the phaser used
	 * @return next phaser phase, negative if terminated
	 */
	private int barrier(Phaser phaser) { return barrier(phaser, false); }

	private int barrier(Phaser phaser, boolean startOfTick) {
		boolean reacquire = false;
		try {
			this.tryGiveAwayExclusiveWorldAccess();
			boolean threadOwnsLevel = this.isWorldThread(Thread.currentThread());
			if (threadOwnsLevel) {
				this.releaseLevel();
				reacquire = true;
			}
			int phase = phaser.getPhase();
			this.worldthreader$touchBarrier("barrier-arrive", startOfTick);
			phaser.arrive();
			long waitStart = System.nanoTime();
			int nextPhase;
			boolean idlePausedEligible = startOfTick && phaser == this.tickBarrier;
			try {
				nextPhase = BarrierWait.awaitAdvanceInterruptibly(phaser, phase, this.barrierWaitTimeoutNanos,
						() -> this.mainThreadIdleOrPaused, idlePausedEligible);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				this.barrierExpired(phaser, "barrier interrupted");
				throw new RuntimeException("barrier interrupted"); // unreachable
			} catch (java.util.concurrent.TimeoutException timeout) {
				this.barrierExpired(phaser, "barrier wait timeout");
				throw new RuntimeException(timeout); // unreachable
			}
			addBarrierWait(Thread.currentThread(), System.nanoTime() - waitStart, phaser == this.withinTickBarrier);
			this.worldthreader$touch("barrier-done");
			this.maybeMetricsSummary();
			return nextPhase;
		} catch (Throwable t) {
			this.safeHandleCrash(CrashReport.forThrowable(t, "Worldthreader barrier failed"), t);
			throw t;
		} finally {
			if (reacquire) {
				long reacquireStart = System.nanoTime();
				try { this.reacquireLevel(); } catch (Throwable t) {
					this.safeHandleCrash(CrashReport.forThrowable(t, "Worldthreader barrier reacquire failed"), t);
					throw t;
				}
				addExclusiveWait(Thread.currentThread(), System.nanoTime() - reacquireStart);
			}
		}
	}

	private void safeHandleCrash(CrashReport report, Throwable original) {
		try { this.handleCrash(report); } catch (Throwable handlerFailure) {
			try { original.addSuppressed(handlerFailure); } catch (Throwable ignored) {}
		}
	}

	/**
	 * For some reason a current thread wants to access a world that is not its own.
	 * To guarantee some level of thread-safety, we need to wait until the thread of the other world is not modifying
	 * its world - meaning that it ran into a barrier or also entered this function.
	 * For now, acquiring exclusive access for all worlds at once. This can probably be changed, but then some
	 * threads will have to give away their exclusive access when requesting even more exclusive access. Also, deadlocks
	 * may be possible unless requesting more exclusive access includes releasing all held exclusive access.
	 * <p>
	 * Once exclusive world access is ensured, we can proceed. Releasing the exclusive world access is not possible
	 * until this thread runs into a safe point, because we cannot know for how long the thread is going to access the worlds.
	 * <p>
	 * Assumptions:
	 * After each safe point the threads will no longer access the other worlds until this function is called again.
	 */
    public void waitForExclusiveWorldAccess(boolean noDebug) {
		Thread currentThread = Thread.currentThread();
		Thread thread = this.exclusiveAccess.exclusiveHolder();

		if (this.debug) {
			WorldThreaderMod.LOGGER.debug("Thread {} stacktrace for information:", currentThread);
			WorldThreaderMod.LOGGER.debug("Thread {} stacktrace for information:", currentThread, new Exception());
		}
		if (thread == currentThread) {
			// Reentrant; but still route through core to preserve exact semantics.
		}

		boolean reentrant = (thread == currentThread);
		long exclusiveStartNanos = System.nanoTime();
		this.exclusiveAccess.waitForExclusiveWorldAccess(noDebug);
		long waitNanos = System.nanoTime() - exclusiveStartNanos;
		addExclusiveWait(currentThread, waitNanos);
		if (!reentrant && this.exclusiveAccess.exclusiveHolder() == currentThread) {
			DimensionStats st = this.statsByThread.get(currentThread);
			if (st != null) st.recordAcquisition(this.exclusiveAccess.acquisitionSource());
		}
		if (this.debugLevel == DebugLevel.DETAIL) recordDetailSource(currentThread, waitNanos, reentrant);
		WorldThreadProgress prog = this.progressByThread.get(currentThread);
		if (prog != null) prog.recordEvent(reentrant ? "exclusive-reentrant" : "exclusive-acquire", "", currentThread.getName());
		TickTiming timing = this.tickTimingByThread.get(currentThread);
		if (this.exclusiveAccess.exclusiveHolder() == currentThread && timing != null && timing.exclusiveAcquiredNanos == 0L) {
			timing.exclusiveAcquiredNanos = System.nanoTime();
		}
		//Now we have exclusive world access (or reentrant no-op); ownership set by ExclusiveAccess.Ownership.
    }

	@Override
	public void onTimeout(String message) {
		try { if (this.watchdog != null) this.watchdog.reportNow(message); } catch (Throwable ignored) {}
		java.util.concurrent.TimeoutException timeout = new java.util.concurrent.TimeoutException(message);
		this.handleCrash(CrashReport.forThrowable(timeout, "Worldthreader bounded wait expired"));
		throw new RuntimeException(message, timeout); // never return to continue
	}

	@Override
	public void setOwner(Thread currentThread) {
		setOwnershipOfAllThreadOwnedObjects(currentThread);
	}

	@Override
	public void resetOwnership() {
		resetOwnershipOfAllThreadOwnedObjects();
	}

	private void restoreOwnershipToServerThread() {
		if (this.serverThread != null) setOwnershipOfAllThreadOwnedObjects(this.serverThread);
	}

	private void setOwnershipOfAllThreadOwnedObjects(Thread currentThread) {
		this.worldThreadSet.forEachOwned((owner, threadOwnedObjects) -> {
			for (ThreadOwnedObject threadOwnedObject : threadOwnedObjects) {
				if (threadOwnedObject != null) {
					threadOwnedObject.worldthreader$setOwningThread(currentThread);
				}
			}
		});
    }

	private void resetOwnershipOfAllThreadOwnedObjects() {
        this.worldThreadSet.forEachOwned((owner, threadOwnedObjects) -> {
            for (ThreadOwnedObject threadOwnedObject : threadOwnedObjects) {
                if (threadOwnedObject != null) {
                    threadOwnedObject.worldthreader$setOwningThread(owner);
                }
            }
        });
    }

    public void tryGiveAwayExclusiveWorldAccess() {
		Thread currentThread = Thread.currentThread();
		boolean wasHolder = this.exclusiveAccess.exclusiveHolder() == currentThread;
		this.exclusiveAccess.tryGiveAwayExclusiveWorldAccess();
		TickTiming timing = this.tickTimingByThread.get(currentThread);
		if (wasHolder && timing != null && timing.exclusiveAcquiredNanos > 0L) {
			long holdNanos = Math.max(0L, System.nanoTime() - timing.exclusiveAcquiredNanos);
			timing.exclusiveHoldNanos += holdNanos;
			timing.exclusiveAcquiredNanos = 0L;
		}
    }


	public synchronized void handleCrash(CrashReport crashReport) {
		if (this.crashReport == null) {
			this.crashReport = crashReport;
			try { this.worldthreader$markFailed(Thread.currentThread(), crashReport.getException()); } catch (Throwable ignored) {}
			this.tickBarrier.forceTermination(); //Destroy the tick barrier to prevent all threads from entering a new tick and to wake up the main thread.
            //The main thread will call throwCrashReportIfPresent()
			this.withinTickBarrier.forceTermination();
			this.exclusiveAccess.terminate(false); // Defer ownership restoration until worker join completes.
		} else {
			try { this.worldthreader$markFailed(Thread.currentThread(), crashReport.getException()); } catch (Throwable ignored) {}
			this.crashReport.addCategory("Crashing while already crashing").setDetail("Crash Report", crashReport);
		}
	}

	public void throwCrashIfPresent() {
		if (this.crashReport != null) {
			WorldThreaderMod.LOGGER.warn("Server crash report created. Giving threads a chance to finish gracefully...");
			//Give all world threads the opportunity to finish gracefully.
			this.worldThreadSet.removeIf(thread -> {
				try {
					thread.join(1000);
				} catch (InterruptedException ignored) {

				}
				return !thread.isAlive();
			});
			this.withinTickBarrier.forceTermination();
			this.worldThreadSet.removeIf(thread -> {
				try {
					thread.join(1000);
				} catch (InterruptedException ignored) {

				}
				return !thread.isAlive();
			});
			if (this.worldThreadSet.isEmpty()) restoreOwnershipToServerThread();

			// read-only per-thread health in crash reports
			try {
				CrashReportCategory healthCat = this.crashReport.addCategory("WorldThreader per-thread health");
				healthCat.setDetail("States", this.worldthreader$healthReport());
				for (WorldThreadHealth h : this.worldthreader$health()) {
					healthCat.setDetail("Thread " + h.threadName(), h);
				}
			} catch (Throwable ignored) {}
			if (!this.worldThreadSet.isEmpty()) {
				CrashReportCategory levelThreadsNotFinishedGracefully = this.crashReport.addCategory("Level threads not finished gracefully");
				this.worldThreadSet.forEach((thread, level) -> {
					//Append to crash report
					levelThreadsNotFinishedGracefully.setDetail("Level", level);
					levelThreadsNotFinishedGracefully.setDetail("Thread", thread);
					levelThreadsNotFinishedGracefully.setDetail("Stacktrace", thread.getStackTrace());
				});
			}
			throw new ReportedException(this.crashReport);
		}
	}

    public void updateThreadsafePlayerInfos(Collection<ServerPlayer> players) {
        this.lastPlayerInfos.clear();
		for (ServerPlayer player : players) {
            this.lastPlayerInfos.put(player.getUUID(), new PlayerInfo(player));
        }
    }

    public void updateThreadsafeUUIDInfos(Iterable<ServerLevel> allLevels) {
        this.interdimensionalEntityInfo = new InterdimensionalEntityInfo(allLevels);
    }

    public ServerLevel getUUIDLevel(UUID uUID, ServerLevel except) {
        for (Reference2ReferenceMap.Entry<ServerLevel, Set<UUID>> pair : this.interdimensionalEntityInfo.existingEntities().reference2ReferenceEntrySet()) {
            if (except != pair.getKey() && pair.getValue().contains(uUID)) {
                return pair.getKey();
            }
        }
        return null;
    }

	public record PlayerInfo(boolean dead, boolean removed, boolean wonGame,
							 GameType gameMode) {
        public PlayerInfo(ServerPlayer player) {
			this(player.isDeadOrDying(), player.isRemoved(), player.wonGame, player.gameMode());
        }
    }

	public boolean wasUUIDAPlayer(UUID uuid) {
		return this.lastPlayerInfos.containsKey(uuid);
	}

    public boolean wasPlayerAlive(UUID uuid, boolean fallback) {
        PlayerInfo playerInfo = this.lastPlayerInfos.get(uuid);
        return playerInfo == null ? fallback : !playerInfo.dead() && !playerInfo.removed();
    }

    public boolean wasPlayerDead(UUID uuid) {
        PlayerInfo playerInfo = this.lastPlayerInfos.get(uuid);
        return playerInfo != null && playerInfo.dead();
    }


    public boolean wasPlayerWonGame(UUID uuid) {
        PlayerInfo playerInfo = this.lastPlayerInfos.get(uuid);
        return playerInfo != null && playerInfo.wonGame();
    }

	public GameType getLastPlayerGameMode(UUID uuid) {
		PlayerInfo playerInfo = this.lastPlayerInfos.get(uuid);
		return playerInfo != null ? playerInfo.gameMode() : null;
	}

}
