package me.blueslime.meteor.actions.runtime;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Bounded, asynchronous program dispatcher. No worker sleeps or waits for an effect stage. Source
 * order and absolute timeline order each serialize their own effects. A per-player admission lane
 * remains occupied until physical retirement, even after logical cancellation.
 */
public final class ActionRuntime implements ActionEngine {
    private static final long MAX_DELAY = Duration.ofMinutes(10).toNanos();
    private final TaskScope workers;
    private final ExpressionRuntime expressions;
    private final ScheduledThreadPoolExecutor clock;
    private final int maximum, perLane;
    private final long limit;
    private final Duration shutdownTimeout;
    private final Map<Object, ArrayDeque<Run>> lanes = new HashMap<>();
    private final Set<Run> runs = new HashSet<>();
    private boolean closed;

    private record PlayerLane(
        UUID player
    ) {}

    private record CustomLane(
        String key
    ) {}

    private record InvocationLane(
        UUID id
    ) {}

    private record Timed(
        long offset,
        int order,
        ActionPlan.Step step,
        ActionInstruction.Prepared prepared,
        boolean await
    ) {}

    private record Work(
        ActionPlan.Step step,
        Timed timed,
        ActionPlan.Delay after
    ) {}

    public ActionRuntime(
        TaskExecutor executor,
        NamespacedKey owner,
        ExpressionRuntime expressions,
        int maximum,
        Duration limit
    ) {
        this(executor, owner, expressions, maximum, Math.min(32, maximum), limit);
    }

    public ActionRuntime(
        TaskExecutor executor,
        NamespacedKey owner,
        ExpressionRuntime expressions,
        int maximum,
        int perLane,
        Duration limit
    ) {
        Objects.requireNonNull(limit);
        if (maximum < 1
            || perLane < 1
            || perLane > maximum
            || limit.isZero()
            || limit.isNegative()
            || limit.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Execution limits");
        }
        this.expressions = Objects.requireNonNull(expressions);
        this.maximum = maximum;
        this.perLane = perLane;
        this.limit = limit.toNanos();
        shutdownTimeout = executor.limits().shutdownTimeout();
        workers = executor.openScope(owner);
        clock = new ScheduledThreadPoolExecutor(
            1,
            Thread.ofPlatform()
                .daemon()
                .name("meteor-actions-" + owner.path())
                .inheritInheritableThreadLocals(false)
                .factory()
        );
        clock.setRemoveOnCancelPolicy(true);
        clock.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public ActionExecution execute(ActionPlan plan, ActionContext context) {
        return execute(plan, context, ActionExecutionOptions.defaults());
    }

    @Override
    public ActionExecution execute(
        ActionPlan plan,
        ActionContext context,
        ActionExecutionOptions options
    ) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(context);
        Objects.requireNonNull(options);
        Object lane = options.independent()
            ? new InvocationLane(context.invocationId())
            : options.serialKey()
                .<Object>map(CustomLane::new)
                .orElseGet(
                    () -> context.player()
                        .<Object>map(PlayerLane::new)
                        .orElseGet(
                            () -> new InvocationLane(
                                context
                                    .invocationId()
                            )
                        )
                );
        var run = new Run(plan, context, options, lane);
        Run evict = null;
        boolean start = false;
        String rejected = null;
        synchronized (this) {
            if (closed) {
                rejected = "Action runtime closed";
            } else {
                var queue = lanes.get(lane);
                if (queue != null
                    && options.overflow() == ActionExecutionOptions.Overflow.COALESCE) {
                    for (var candidate : queue) {
                        if (candidate != queue.peekFirst()
                            && candidate.options.coalesceKey().equals(options.coalesceKey())) {
                            evict = candidate;
                            break;
                        }
                    }
                }
                if (evict == null
                    && queue != null
                    && (queue.size() >= perLane || runs.size() >= maximum)
                    && options.overflow() == ActionExecutionOptions.Overflow.DROP_OLDEST) {
                    var it = queue.iterator();
                    if (it.hasNext()) {
                        it.next();
                    }
                    if (it.hasNext()) {
                        evict = it.next();
                    }
                }
                int released = evict == null ? 0 : 1;
                if (runs.size() - released >= maximum
                    || queue != null && queue.size() - released >= perLane) {
                    rejected = "Action dispatch capacity";
                } else if (!context.begin()) {
                    rejected = "Action context already used or cancelled";
                } else {
                    if (queue == null) {
                        queue = new ArrayDeque<>();
                        lanes.put(lane, queue);
                    }
                    if (evict != null) {
                        queue.remove(evict);
                        runs.remove(evict);
                    }
                    start = queue.isEmpty();
                    queue.addLast(run);
                    runs.add(run);
                }
            }
        }
        if (rejected != null) {
            run.reject(rejected);
            return run;
        }
        if (evict != null) {
            evict.finish(
                ActionExecution.State.CANCELLED,
                new CancellationException("Superseded queued invocation"),
                true
            );
        }
        run.armDeadline();
        if (start) {
            run.start();
        }
        return run;
    }

    private void retire(Run run) {
        Run next = null;
        synchronized (this) {
            if (!runs.remove(run)) {
                return;
            }
            var queue = lanes.get(run.lane);
            if (queue != null) {
                boolean head = queue.peekFirst() == run;
                queue.remove(run);
                if (queue.isEmpty()) {
                    lanes.remove(run.lane);
                } else if (head && !closed) {
                    next = queue.peekFirst();
                }
            }
            notifyAll();
        }
        if (next != null) {
            next.start();
        }
    }

    @Override
    public int cancelPlayer(UUID player) {
        List<Run> copy;
        synchronized (this) {
            copy = runs.stream()
                .filter(r -> r.context.player().filter(player::equals).isPresent())
                .toList();
        }
        int count = 0;
        for (var run : copy) {
            if (run.cancel()) {
                count++;
            }
        }
        return count;
    }

    public synchronized int active() {
        return runs.size();
    }

    /**
     * Stop admissions, cancel schedules, interrupt active worker bodies, but retain effects until
     * they physically exit.
     */
    public void shutdown() {
        List<Run> copy;
        synchronized (this) {
            closed = true;
            copy = List.copyOf(runs);
        }
        for (var run : copy) {
            run.cancel();
        }
        clock.shutdownNow();
        workers.shutdown();
    }

    public synchronized boolean awaitRetirement(Duration timeout) throws InterruptedException {
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("Negative timeout");
        }
        long end = System.nanoTime() + timeout.toNanos();
        while (!runs.isEmpty()) {
            long left = end - System.nanoTime();
            if (left <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
        return true;
    }

    @Override
    public void close() {
        shutdown();
        workers.close();
        try {
            if (!awaitRetirement(shutdownTimeout)
                || !clock.awaitTermination(shutdownTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException(
                    "Action effects still physically outstanding; retire their owner before retrying"
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted action retirement", e);
        }
    }

    private static long delay(ActionPlan.Delay delay, ActionContext context) {
        var value = Objects.requireNonNull(delay.resolve(context));
        if (value.isNegative() || value.compareTo(Duration.ofNanos(MAX_DELAY)) > 0) {
            throw new IllegalArgumentException("Delay outside bounds");
        }
        return value.toNanos();
    }

    private final class Run implements ActionExecution {
        final ActionPlan plan;
        final ActionContext context;
        final ActionExecutionOptions options;
        final Object lane;
        final CompletableFuture<Outcome> completion = new CompletableFuture<>();
        final long deadline = System.nanoTime() + limit;
        final PriorityQueue<Timed> timeline = new PriorityQueue<>(
            Comparator.comparingLong(Timed::offset).thenComparingInt(Timed::order)
        );
        ScheduledFuture<?> wake, deadlineAlarm;
        TaskHandle<?> job;
        long startNanos, programReady, ticket;
        int cursor, executed, skipped, pendingStages;
        boolean started,
            workerActive,
            programBlocked,
            timelineBlocked,
            barrier,
            programDone,
            terminal,
            retired;
        ActionPlan.Delay pendingAfter;

        Run(ActionPlan plan, ActionContext context, ActionExecutionOptions options, Object lane) {
            this.plan = plan;
            this.context = context;
            this.options = options;
            this.lane = lane;
        }

        void reject(String reason) {
            completion.complete(
                new Outcome(
                    State.REJECTED,
                    0,
                    0,
                    Optional.of(new RejectedExecutionException(reason))
                )
            );
        }

        @Override
        public CompletionStage<Outcome> result() {
            return completion.minimalCompletionStage();
        }

        @Override
        public boolean cancel() {
            return finish(State.CANCELLED, new CancellationException("Action cancelled"), true);
        }

        void armDeadline() {
            try {
                synchronized (this) {
                    if (terminal) {
                        return;
                    }
                    deadlineAlarm = clock.schedule(
                        () -> finish(
                            State.FAILED,
                            new TimeoutException("Action deadline reached"),
                            true
                        ),
                        Math.max(0, deadline - System.nanoTime()),
                        TimeUnit.NANOSECONDS
                    );
                }
            } catch (RejectedExecutionException ex) {
                finish(State.REJECTED, ex, true);
            }
        }

        void start() {
            synchronized (this) {
                if (terminal || started) {
                    return;
                }
                started = true;
                startNanos = programReady = System.nanoTime();
            }
            kick();
        }

        private long nextReady(long now) {
            if (!started || terminal) {
                return Long.MAX_VALUE;
            }
            long earliest = Long.MAX_VALUE;
            if (!timelineBlocked && !timeline.isEmpty()) {
                earliest = Math.min(earliest, startNanos + timeline.peek().offset() - now);
            }
            if (!programBlocked && !barrier && !programDone) {
                earliest = Math.min(earliest, programReady - now);
            }
            if (programDone && !timelineBlocked && timeline.isEmpty() && pendingStages == 0) {
                return 0;
            }
            return earliest;
        }

        void kick() {
            long currentTicket;
            try {
                synchronized (this) {
                    if (terminal || !started || workerActive) {
                        return;
                    }
                    long ready = nextReady(System.nanoTime());
                    if (wake != null) {
                        wake.cancel(false);
                        wake = null;
                    }
                    if (ready == Long.MAX_VALUE) {
                        return;
                    }
                    if (ready > 0) {
                        wake = clock.schedule(this::kick, ready, TimeUnit.NANOSECONDS);
                        return;
                    }
                    workerActive = true;
                    currentTicket = ++ticket;
                }
                var handle = workers.<Void>submit(
                    token -> {
                        token.checkpoint();
                        pump();
                        return null;
                    }
                );
                synchronized (this) {
                    if (workerActive && ticket == currentTicket) {
                        job = handle;
                        if (terminal && context.cancelled()) {
                            handle.cancel();
                        }
                    }
                }
                handle.result().whenComplete((r, e) -> workerFinished(currentTicket, r, e));
            } catch (RejectedExecutionException ex) {
                synchronized (this) {
                    workerActive = false;
                }
                finish(State.REJECTED, ex, true);
                maybeRetire();
            }
        }

        private void workerFinished(long currentTicket, TaskResult<Void> result, Throwable error) {
            synchronized (this) {
                if (ticket != currentTicket) {
                    return;
                }
                workerActive = false;
                job = null;
            }
            if (error != null) {
                finish(State.FAILED, error, true);
            } else if (result instanceof TaskResult.Failure<?> f) {
                finish(State.FAILED, f.cause(), true);
            } else if (result instanceof TaskResult.Cancelled<?> c) {
                finish(State.CANCELLED, c.cause(), true);
            }
            maybeRetire();
            kick();
        }

        private Work choose() {
            synchronized (this) {
                if (terminal) {
                    return null;
                }
                long now = System.nanoTime();
                if (deadline - now <= 0) {
                    return null;
                }
                if (!timelineBlocked
                    && !timeline.isEmpty()
                    && startNanos + timeline.peek().offset() - now <= 0) {
                    timelineBlocked = true;
                    return new Work(null, timeline.remove(), null);
                }
                if (!programBlocked && !barrier && !programDone && programReady - now <= 0) {
                    if (pendingAfter != null) {
                        var after = pendingAfter;
                        pendingAfter = null;
                        return new Work(null, null, after);
                    }
                    if (cursor == plan.steps().size()) {
                        programDone = true;
                        return null;
                    }
                    return new Work(plan.steps().get(cursor++), null, null);
                }
                return null;
            }
        }

        private void pump() {
            try {
                // The pump runs trusted preparation/dispatch only, never sleeps or joins effect
                // futures.
                for (int quota = 0; quota < 64; quota++) {
                    context.check();
                    if (deadline - System.nanoTime() <= 0) {
                        finish(State.FAILED, new TimeoutException("Action deadline reached"), true);
                        return;
                    }
                    Work work = choose();
                    if (work == null) {
                        boolean complete;
                        synchronized (this) {
                            complete = !terminal
                                && programDone
                                && timeline.isEmpty()
                                && !timelineBlocked
                                && pendingStages == 0;
                        }
                        if (complete) {
                            finish(State.COMPLETED, null, false);
                        }
                        return;
                    }
                    if (work.after() != null) {
                        long pause = delay(work.after(), context);
                        synchronized (this) {
                            programReady = System.nanoTime() + pause;
                        }
                        continue;
                    }
                    if (work.timed() != null) {
                        applyTimed(work.timed());
                        continue;
                    }
                    scheduleSource(work.step());
                }
            } catch (CancellationException ex) {
                finish(State.CANCELLED, ex, true);
            } catch (Throwable ex) {
                finish(State.FAILED, ex, true);
                if (ex instanceof Error e) {
                    throw e;
                }
            }
        }

        private boolean passes(ActionPlan.Step step) {
            return step.condition().isEmpty()
                || expressions
                    .evaluate(step.condition().orElseThrow(), context.variables())
                    .bool();
        }

        private void scheduleSource(ActionPlan.Step step) throws Exception {
            if (step.timing() instanceof ActionPlan.Barrier) {
                synchronized (this) {
                    if (terminal) {
                        return;
                    }
                    executed++;
                    barrier = timelineBlocked || !timeline.isEmpty();
                }
                return;
            }
            if (step.timing() instanceof ActionPlan.At at) {
                long offset = delay(at.delay(), context);
                if (at.relative()) {
                    offset = Math.addExact(Math.max(0, System.nanoTime() - startNanos), offset);
                }
                var prepared = step.prepareAtScheduling()
                    ? Objects.requireNonNull(step.instruction().prepare(context))
                    : null;
                synchronized (this) {
                    if (terminal) {
                        return;
                    }
                    timeline.add(new Timed(offset, cursor, step, prepared, at.await()));
                    if (at.await()) {
                        programBlocked = true;
                    }
                }
                return;
            }
            if (!passes(step)) {
                synchronized (this) {
                    skipped++;
                }
                return;
            }
            var prepared = Objects.requireNonNull(step.instruction().prepare(context));
            synchronized (this) {
                if (terminal) {
                    return;
                }
                programBlocked = true;
            }
            apply(
                prepared,
                false,
                false,
                step.timing() instanceof ActionPlan.After after ? after.delay() : null
            );
        }

        private void applyTimed(Timed timed) throws Exception {
            if (!passes(timed.step())) {
                synchronized (this) {
                    skipped++;
                    finishLane(true, timed.await(), null);
                }
                return;
            }
            var prepared = timed.prepared() != null
                ? timed.prepared()
                : Objects.requireNonNull(timed.step().instruction().prepare(context));
            apply(prepared, true, timed.await(), null);
        }

        private void apply(
            ActionInstruction.Prepared prepared,
            boolean timed,
            boolean await,
            ActionPlan.Delay after
        )
            throws Exception {
            context.check();
            synchronized (this) {
                if (terminal) {
                    return;
                }
                pendingStages++;
            }
            CompletionStage<ActionInstruction.Result> stage;
            try {
                context.check();
                stage = Objects.requireNonNull(prepared.execute());
            } catch (Throwable ex) {
                synchronized (this) {
                    pendingStages--;
                }
                throw ex;
            }
            stage.whenComplete(
                (result, error) -> effectFinished(timed, await, after, result, error)
            );
        }

        /**
         * Only state mutation under lock. Delay evaluation runs later in the pump, not native
         * callback.
         */
        private void effectFinished(
            boolean timed,
            boolean await,
            ActionPlan.Delay after,
            ActionInstruction.Result result,
            Throwable error
        ) {
            boolean live;
            synchronized (this) {
                pendingStages--;
                live = !terminal;
                if (live && error == null && result != null) {
                    executed++;
                    if (result == ActionInstruction.Result.CONTINUE) {
                        finishLane(timed, await, after);
                    }
                }
            }
            if (live) {
                if (error != null) {
                    Throwable cause = error instanceof CompletionException && error.getCause() != null
                        ? error.getCause()
                        : error;
                    finish(
                        cause instanceof CancellationException ? State.CANCELLED : State.FAILED,
                        cause,
                        true
                    );
                } else if (result == null) {
                    finish(State.FAILED, new IllegalStateException("Null action result"), true);
                } else if (result == ActionInstruction.Result.STOP) {
                    finish(State.STOPPED, null, true);
                }
            }
            maybeRetire();
            kick();
        }

        private void finishLane(boolean timed, boolean await, ActionPlan.Delay after) {
            if (timed) {
                timelineBlocked = false;
                if (await) {
                    programBlocked = false;
                }
                if (timeline.isEmpty()) {
                    barrier = false;
                }
            } else {
                programBlocked = false;
                pendingAfter = after;
            }
        }

        boolean finish(State state, Throwable error, boolean cancelContext) {
            TaskHandle<?> interrupt;
            Outcome outcome;
            synchronized (this) {
                if (terminal) {
                    return false;
                }
                terminal = true;
                if (wake != null) {
                    wake.cancel(false);
                }
                if (deadlineAlarm != null) {
                    deadlineAlarm.cancel(false);
                }
                timeline.clear();
                pendingAfter = null;
                interrupt = job;
                outcome = new Outcome(state, executed, skipped, Optional.ofNullable(error));
            }
            // Cancelling a current worker is needed for explicit user/timeout cancellation.
            // STOP from an effect is a logical stop. Context guard suppresses queued effects.
            if (cancelContext) {
                context.cancel();
                if (interrupt != null) {
                    interrupt.cancel();
                }
            }
            completion.complete(outcome);
            maybeRetire();
            return true;
        }

        private void maybeRetire() {
            boolean release;
            synchronized (this) {
                release = terminal && !workerActive && pendingStages == 0 && !retired;
                if (release) {
                    retired = true;
                }
            }
            if (release) {
                retire(this);
            }
        }
    }
}
