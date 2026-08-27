package com.tao.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.tao.agent.SingleProblemClassifyWithRagAgent;
import com.tao.common.CommonTool;
import com.tao.service.api.ProblemClassifier;
import com.tao.service.normalize.ProblemClassifyNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Component
public class LlmProblemClassifier implements ProblemClassifier {

    private static final int MAX_PARALLEL_PROBLEMS = 4;
    private static final Duration DEFAULT_ADMISSION_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration DEFAULT_TASK_TIMEOUT = Duration.ofSeconds(125);

    private final SingleProblemClassifyWithRagAgent singleProblemClassifyWithRagAgent;
    private final ProblemClassifyNormalizer problemClassifyNormalizer;
    private final ObjectMapper objectMapper;
    private final long admissionTimeoutNanos;
    private final long taskTimeoutNanos;
    private final Semaphore classificationSlots = new Semaphore(MAX_PARALLEL_PROBLEMS, true);
    private final ExecutorService classificationExecutor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("problem-classify-", 0).factory()
    );

    @Autowired
    public LlmProblemClassifier(
            SingleProblemClassifyWithRagAgent singleProblemClassifyWithRagAgent,
            ProblemClassifyNormalizer problemClassifyNormalizer,
            ObjectMapper objectMapper) {
        this(
                singleProblemClassifyWithRagAgent,
                problemClassifyNormalizer,
                objectMapper,
                DEFAULT_ADMISSION_TIMEOUT,
                DEFAULT_TASK_TIMEOUT
        );
    }

    public LlmProblemClassifier(
            SingleProblemClassifyWithRagAgent singleProblemClassifyWithRagAgent,
            ProblemClassifyNormalizer problemClassifyNormalizer,
            ObjectMapper objectMapper,
            Duration admissionTimeout,
            Duration taskTimeout) {
        this.singleProblemClassifyWithRagAgent = singleProblemClassifyWithRagAgent;
        this.problemClassifyNormalizer = problemClassifyNormalizer;
        this.objectMapper = objectMapper;
        this.admissionTimeoutNanos = positiveNanos(admissionTimeout, "admissionTimeout");
        this.taskTimeoutNanos = positiveNanos(taskTimeout, "taskTimeout");
    }

    @Override
    public String classify(String info, String problemExactJson) {
        try {
            CommonTool commonTool = new CommonTool();
            String cleanedProblems = commonTool.cleanResult(problemExactJson);
            if (cleanedProblems == null) {
                log.warn("问题列表 problems 为空或不是 JSON");
                return "[]";
            }

            JsonNode root = objectMapper.readTree(cleanedProblems);
            if (!root.isArray()) {
                return classifySingleInputWithLimits(info, cleanedProblems);
            }

            ArrayNode problemArray = (ArrayNode) root;
            ArrayNode resultArray = objectMapper.createArrayNode();
            if (problemArray.isEmpty()) {
                return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(resultArray);
            }

            List<ClassificationTask<List<JsonNode>>> tasks =
                    new ArrayList<>(problemArray.size());
            try {
                for (JsonNode item : problemArray) {
                    String oneProblemJson = objectMapper.writeValueAsString(item);
                    tasks.add(submitClassification(info, oneProblemJson, tasks));
                }

                for (ClassificationTask<List<JsonNode>> task : tasks) {
                    for (JsonNode node : awaitResult(task)) {
                        resultArray.add(node);
                    }
                }
            } catch (InterruptedException e) {
                cancelUnfinished(tasks);
                Thread.currentThread().interrupt();
                log.warn("并发问题分类被中断，已取消未完成任务并返回空数组", e);
                return "[]";
            } catch (ClassificationOverloadedException e) {
                cancelUnfinished(tasks);
                log.warn("问题分类并发已满，准入等待超时，快速返回空数组");
                return "[]";
            } catch (TimeoutException e) {
                cancelUnfinished(tasks);
                log.warn("问题分类任务超过截止时间，已取消未完成任务并返回空数组");
                return "[]";
            } catch (ExecutionException e) {
                cancelUnfinished(tasks);
                log.error("并发单问题分类失败，已取消未完成任务并保持整批失败语义", e.getCause());
                return "[]";
            } catch (RejectedExecutionException e) {
                cancelUnfinished(tasks);
                log.warn("问题分类执行器拒绝任务，快速返回空数组", e);
                return "[]";
            }

            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(resultArray);
        } catch (Exception e) {
            log.error("LLM 问题分类失败，直接返回空数组", e);
            return "[]";
        }
    }

    private String classifySingleInputWithLimits(String info, String oneProblemJson) {
        List<ClassificationTask<String>> tasks = new ArrayList<>(1);
        try {
            ClassificationTask<String> task = submitTask(
                    () -> {
                        String oneResultRaw =
                                singleProblemClassifyWithRagAgent.classifySingleProblemWithRag(
                                        info,
                                        oneProblemJson
                                );
                        log.info("单个问题分类 Agent 输出结果: {}", oneResultRaw);
                        return problemClassifyNormalizer.normalize(oneResultRaw);
                    },
                    admissionTimeoutNanos,
                    false
            );
            tasks.add(task);
            return awaitResult(task);
        } catch (InterruptedException e) {
            cancelUnfinished(tasks);
            Thread.currentThread().interrupt();
            log.warn("单问题分类被中断，已取消未完成任务并返回空数组", e);
            return "[]";
        } catch (ClassificationOverloadedException e) {
            cancelUnfinished(tasks);
            log.warn("单问题分类并发已满，准入等待超时，快速返回空数组");
            return "[]";
        } catch (TimeoutException e) {
            cancelUnfinished(tasks);
            log.warn("单问题分类任务超过截止时间，已取消任务并返回空数组");
            return "[]";
        } catch (ExecutionException e) {
            cancelUnfinished(tasks);
            log.error("单问题分类失败，返回空数组", e.getCause());
            return "[]";
        } catch (RejectedExecutionException e) {
            cancelUnfinished(tasks);
            log.warn("问题分类执行器拒绝单问题任务，快速返回空数组", e);
            return "[]";
        }
    }

    private ClassificationTask<List<JsonNode>> submitClassification(
            String info,
            String oneProblemJson,
            List<ClassificationTask<List<JsonNode>>> ownedTasks)
            throws InterruptedException, TimeoutException {
        PermitWait permitWait = resolvePermitWait(ownedTasks);
        return submitTask(
                () -> classifyOne(info, oneProblemJson),
                permitWait.waitNanos(),
                permitWait.waitingForOwnedTask()
        );
    }

    private <T> ClassificationTask<T> submitTask(
            Callable<T> callable,
            long permitWaitNanos,
            boolean waitingForOwnedTask)
            throws InterruptedException, TimeoutException {
        if (permitWaitNanos <= 0) {
            throw new TimeoutException("已有分类任务超过截止时间");
        }

        if (!classificationSlots.tryAcquire(permitWaitNanos, TimeUnit.NANOSECONDS)) {
            if (waitingForOwnedTask) {
                throw new TimeoutException("等待已有分类任务释放并发槽超时");
            }
            throw new ClassificationOverloadedException();
        }

        PermitLease permitLease = new PermitLease(classificationSlots);
        long deadlineNanos = saturatedAdd(System.nanoTime(), taskTimeoutNanos);
        try {
            Future<TimedResult<T>> future = classificationExecutor.submit(() -> {
                if (!permitLease.tryStart()) {
                    throw new CancellationException("分类任务已在启动前取消");
                }
                try {
                    T value = callable.call();
                    long completedAtNanos = System.nanoTime();
                    if (isAfter(completedAtNanos, deadlineNanos)) {
                        throw new TimeoutException("分类任务完成时已超过截止时间");
                    }
                    return new TimedResult<>(value, completedAtNanos);
                } finally {
                    permitLease.releaseAfterRun();
                }
            });
            return new ClassificationTask<>(future, permitLease, deadlineNanos);
        } catch (RuntimeException e) {
            permitLease.releaseBeforeStart();
            throw e;
        }
    }

    private PermitWait resolvePermitWait(
            List<? extends ClassificationTask<?>> ownedTasks) {
        if (ownedTasks.isEmpty()) {
            return new PermitWait(admissionTimeoutNanos, false);
        }

        long earliestDeadlineNanos = Long.MAX_VALUE;
        for (ClassificationTask<?> task : ownedTasks) {
            if (!task.future().isDone()) {
                earliestDeadlineNanos = Math.min(
                        earliestDeadlineNanos,
                        task.deadlineNanos()
                );
            }
        }
        if (earliestDeadlineNanos == Long.MAX_VALUE) {
            return new PermitWait(admissionTimeoutNanos, false);
        }
        return new PermitWait(
                remainingNanos(earliestDeadlineNanos),
                true
        );
    }

    private <T> T awaitResult(ClassificationTask<T> task)
            throws InterruptedException, ExecutionException, TimeoutException {
        Future<TimedResult<T>> future = task.future();
        TimedResult<T> timedResult;
        if (future.isDone()) {
            timedResult = future.get();
        } else {
            long remainingNanos = remainingNanos(task.deadlineNanos());
            if (remainingNanos <= 0) {
                throw new TimeoutException("分类任务超过截止时间");
            }
            timedResult = future.get(remainingNanos, TimeUnit.NANOSECONDS);
        }

        if (isAfter(timedResult.completedAtNanos(), task.deadlineNanos())) {
            throw new TimeoutException("分类任务完成时已超过截止时间");
        }
        return timedResult.value();
    }

    private void cancelUnfinished(
            List<? extends ClassificationTask<?>> tasks) {
        for (ClassificationTask<?> task : tasks) {
            if (!task.future().isDone()) {
                task.future().cancel(true);
                task.permitLease().releaseBeforeStart();
            }
        }
    }

    private List<JsonNode> classifyOne(String info, String oneProblemJson) throws Exception {
        log.info("开始并发执行单问题 RAG 分类: {}", oneProblemJson);
        String oneResultRaw =
                singleProblemClassifyWithRagAgent.classifySingleProblemWithRag(info, oneProblemJson);
        String oneResult = problemClassifyNormalizer.normalize(oneResultRaw);
        log.info("单问题分类 Agent 原输出清洗后的结果: {}", oneResult);
        if (!hasUsableResult(oneResult)) {
            log.warn("单问题分类返回空或非 JSON，跳过。问题: {}", oneProblemJson);
            return List.of();
        }

        try {
            JsonNode parsed = objectMapper.readTree(oneResult);
            List<JsonNode> results = new ArrayList<>();
            if (parsed.isArray()) {
                parsed.forEach(results::add);
            } else if (!parsed.isNull()) {
                results.add(parsed);
            }
            return results;
        } catch (Exception e) {
            log.warn("解析单问题分类结果失败，跳过该条。原始结果: {}", oneResult, e);
            return List.of();
        }
    }

    @PreDestroy
    public void shutdownExecutor() {
        classificationExecutor.shutdown();
        try {
            if (!classificationExecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                List<Runnable> cancelledTasks = classificationExecutor.shutdownNow();
                log.warn("问题分类线程池未在 30 秒内结束，已取消 {} 个待执行任务", cancelledTasks.size());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            classificationExecutor.shutdownNow();
            log.warn("等待问题分类线程池结束时被中断", e);
        }
    }

    private boolean hasUsableResult(String result) {
        return result != null && !result.isBlank() && !"[]".equals(result.trim());
    }

    private static long positiveNanos(Duration duration, String name) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " 必须大于 0");
        }
        return duration.toNanos();
    }

    private static long saturatedAdd(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private static long remainingNanos(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        return Math.max(remaining, 0);
    }

    private static boolean isAfter(long value, long deadline) {
        return value - deadline > 0;
    }

    private record PermitWait(long waitNanos, boolean waitingForOwnedTask) {
    }

    private record TimedResult<T>(T value, long completedAtNanos) {
    }

    private record ClassificationTask<T>(
            Future<TimedResult<T>> future,
            PermitLease permitLease,
            long deadlineNanos) {
    }

    private static final class ClassificationOverloadedException
            extends RuntimeException {
    }

    private static final class PermitLease {

        private static final int ACQUIRED = 0;
        private static final int RUNNING = 1;
        private static final int RELEASED = 2;

        private final Semaphore semaphore;
        private final AtomicInteger state = new AtomicInteger(ACQUIRED);

        private PermitLease(Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        private boolean tryStart() {
            return state.compareAndSet(ACQUIRED, RUNNING);
        }

        private void releaseBeforeStart() {
            if (state.compareAndSet(ACQUIRED, RELEASED)) {
                semaphore.release();
            }
        }

        private void releaseAfterRun() {
            if (state.compareAndSet(RUNNING, RELEASED)) {
                semaphore.release();
            }
        }
    }
}
