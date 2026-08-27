package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.agent.SingleProblemClassifyWithRagAgent;
import com.tao.service.impl.LlmProblemClassifier;
import com.tao.service.normalize.ProblemClassifyNormalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LlmProblemClassifierConcurrencyTest {

    private static final String KEY_PROBLEM = "问题";
    private static final String KEY_TARGET_PROBLEM = "针对的问题";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<LlmProblemClassifier> classifiers = new ArrayList<>();

    @AfterEach
    void shutdownClassifiers() {
        classifiers.forEach(LlmProblemClassifier::shutdownExecutor);
    }

    @Test
    void shouldClassifyProblemsConcurrentlyWhileKeepingInputOrder() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        CountDownLatch bothStarted = new CountDownLatch(2);
        CountDownLatch releaseClassifications = new CountDownLatch(1);
        CountDownLatch secondCompleted = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        ConcurrentLinkedQueue<String> completionOrder = new ConcurrentLinkedQueue<>();

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problem = extractProblem(invocation.getArgument(1));
                    int activeNow = active.incrementAndGet();
                    maxActive.accumulateAndGet(activeNow, Math::max);
                    bothStarted.countDown();
                    try {
                        if (!releaseClassifications.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("并发分类测试等待放行超时");
                        }
                        if ("第一个问题".equals(problem)) {
                            if (!secondCompleted.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("第二个问题未先完成");
                            }
                            completionOrder.add(problem);
                        } else {
                            completionOrder.add(problem);
                            secondCompleted.countDown();
                        }
                        return classificationResult(problem);
                    } finally {
                        active.decrementAndGet();
                    }
                });

        LlmProblemClassifier classifier = newClassifier(
                agent,
                new ProblemClassifyNormalizer(objectMapper)
        );
        ExecutorService caller = Executors.newSingleThreadExecutor();
        Future<String> resultFuture = caller.submit(() -> classifier.classify(
                "客服与客户的对话",
                problemsJson("第一个问题", "第二个问题")
        ));

        boolean observedConcurrentExecution;
        try {
            observedConcurrentExecution = bothStarted.await(3, TimeUnit.SECONDS);
            releaseClassifications.countDown();
            if (!observedConcurrentExecution) {
                secondCompleted.countDown();
            }

            JsonNode result = objectMapper.readTree(resultFuture.get(5, TimeUnit.SECONDS));
            assertTrue(observedConcurrentExecution, "两个单问题分类应同时进入执行阶段");
            assertTrue(maxActive.get() >= 2, "实际并发数应至少达到 2");
            assertEquals(
                    List.of("第二个问题", "第一个问题"),
                    new ArrayList<>(completionOrder),
                    "测试应确保第二项先完成"
            );
            assertEquals(2, result.size());
            assertEquals("第一个问题", result.get(0).path(KEY_TARGET_PROBLEM).asText());
            assertEquals("第二个问题", result.get(1).path(KEY_TARGET_PROBLEM).asText());
        } finally {
            releaseClassifications.countDown();
            secondCompleted.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    void shouldLimitActiveProblemClassificationsToFour() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        CountDownLatch firstFourStarted = new CountDownLatch(4);
        CountDownLatch fifthStarted = new CountDownLatch(1);
        CountDownLatch releaseClassifications = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problem = extractProblem(invocation.getArgument(1));
                    int activeNow = active.incrementAndGet();
                    maxActive.accumulateAndGet(activeNow, Math::max);
                    if (activeNow <= 4) {
                        firstFourStarted.countDown();
                    } else {
                        fifthStarted.countDown();
                    }
                    try {
                        if (!releaseClassifications.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("并发上限测试等待放行超时");
                        }
                        return classificationResult(problem);
                    } finally {
                        active.decrementAndGet();
                    }
                });

        LlmProblemClassifier classifier = newClassifier(
                agent,
                new ProblemClassifyNormalizer(objectMapper)
        );
        ExecutorService caller = Executors.newSingleThreadExecutor();
        Future<String> resultFuture = caller.submit(() -> classifier.classify(
                "客服与客户的对话",
                problemsJson(
                        "问题1", "问题2", "问题3", "问题4",
                        "问题5", "问题6", "问题7", "问题8"
                )
        ));

        try {
            assertTrue(
                    firstFourStarted.await(3, TimeUnit.SECONDS),
                    "首批应能并发执行 4 个问题"
            );
            assertFalse(
                    fifthStarted.await(500, TimeUnit.MILLISECONDS),
                    "前 4 个问题阻塞时，第 5 个问题不应进入 Agent"
            );
            releaseClassifications.countDown();

            JsonNode result = objectMapper.readTree(resultFuture.get(5, TimeUnit.SECONDS));
            assertEquals(8, result.size());
            assertEquals(4, maxActive.get(), "活跃单问题分类数应严格限制为 4");
        } finally {
            releaseClassifications.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    void shouldApplyTheSameLimitAcrossConcurrentSingleObjectRequests() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        CountDownLatch firstFourStarted = new CountDownLatch(4);
        CountDownLatch fifthStarted = new CountDownLatch(1);
        CountDownLatch releaseClassifications = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problem = extractProblem(invocation.getArgument(1));
                    int activeNow = active.incrementAndGet();
                    maxActive.accumulateAndGet(activeNow, Math::max);
                    if (activeNow <= 4) {
                        firstFourStarted.countDown();
                    } else {
                        fifthStarted.countDown();
                    }
                    try {
                        if (!releaseClassifications.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("单对象并发上限测试等待放行超时");
                        }
                        return classificationResult(problem);
                    } finally {
                        active.decrementAndGet();
                    }
                });

        LlmProblemClassifier classifier = newClassifier(
                agent,
                new ProblemClassifyNormalizer(objectMapper)
        );
        ExecutorService callers = Executors.newFixedThreadPool(5);
        List<Future<String>> results = new ArrayList<>();
        for (int index = 1; index <= 5; index++) {
            String problem = "单问题" + index;
            String problemJson = objectMapper.createObjectNode()
                    .put(KEY_PROBLEM, problem)
                    .toString();
            results.add(callers.submit(
                    () -> classifier.classify("客服与客户的对话", problemJson)
            ));
        }

        try {
            assertTrue(
                    firstFourStarted.await(3, TimeUnit.SECONDS),
                    "前 4 个单对象请求应能并发执行"
            );
            assertFalse(
                    fifthStarted.await(500, TimeUnit.MILLISECONDS),
                    "第 5 个单对象请求不应绕过并发上限"
            );
            releaseClassifications.countDown();

            for (Future<String> result : results) {
                assertEquals(1, objectMapper.readTree(
                        result.get(5, TimeUnit.SECONDS)
                ).size());
            }
            assertEquals(4, maxActive.get());
        } finally {
            releaseClassifications.countDown();
            callers.shutdownNow();
        }
    }

    @Test
    void shouldReturnEmptyBatchWhenAnyAgentInvocationFails() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problem = extractProblem(invocation.getArgument(1));
                    if ("失败问题".equals(problem)) {
                        throw new IllegalStateException("模型调用失败");
                    }
                    return classificationResult(problem);
                });

        LlmProblemClassifier classifier = newClassifier(
                agent,
                new ProblemClassifyNormalizer(objectMapper)
        );

        JsonNode result = objectMapper.readTree(classifier.classify(
                "客服与客户的对话",
                problemsJson("失败问题", "正常问题")
        ));

        assertTrue(result.isArray());
        assertEquals(0, result.size());
    }

    @Test
    void shouldSkipEmptyAndMalformedNormalizedResultsWithoutFailingBatch() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        ProblemClassifyNormalizer normalizer =
                mock(ProblemClassifyNormalizer.class);

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> extractProblem(invocation.getArgument(1)));
        when(normalizer.normalize(anyString()))
                .thenAnswer(invocation -> {
                    String raw = invocation.getArgument(0);
                    return switch (raw) {
                        case "空结果问题" -> "[]";
                        case "格式错误问题" -> "{not-json";
                        default -> classificationResult(raw);
                    };
                });

        LlmProblemClassifier classifier = newClassifier(agent, normalizer);
        JsonNode result = objectMapper.readTree(classifier.classify(
                "客服与客户的对话",
                problemsJson("空结果问题", "格式错误问题", "正常问题")
        ));

        assertEquals(1, result.size());
        assertEquals("正常问题", result.get(0).path(KEY_TARGET_PROBLEM).asText());
    }

    @Test
    void shouldRejectExternalOverloadQuicklyAndRecoverAfterCapacityIsReleased() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        CountDownLatch firstFourStarted = new CountDownLatch(4);
        CountDownLatch releaseClassifications = new CountDownLatch(1);
        AtomicInteger invocations = new AtomicInteger();

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problem = extractProblem(invocation.getArgument(1));
                    invocations.incrementAndGet();
                    if (problem.startsWith("占用问题")) {
                        firstFourStarted.countDown();
                        if (!releaseClassifications.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("占用任务未被测试释放");
                        }
                    }
                    return classificationResult(problem);
                });

        LlmProblemClassifier classifier = newClassifier(
                agent,
                new ProblemClassifyNormalizer(objectMapper),
                Duration.ofMillis(80),
                Duration.ofSeconds(5)
        );
        ExecutorService callers = Executors.newFixedThreadPool(4);
        List<Future<String>> occupied = new ArrayList<>();
        for (int index = 1; index <= 4; index++) {
            String problem = "占用问题" + index;
            occupied.add(callers.submit(() -> classifier.classify(
                    "客服与客户的对话",
                    objectMapper.createObjectNode().put(KEY_PROBLEM, problem).toString()
            )));
        }

        try {
            assertTrue(firstFourStarted.await(3, TimeUnit.SECONDS));
            long startedAt = System.nanoTime();
            JsonNode overloaded = objectMapper.readTree(classifier.classify(
                    "客服与客户的对话",
                    objectMapper.createObjectNode().put(KEY_PROBLEM, "过载问题").toString()
            ));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(
                    System.nanoTime() - startedAt
            );

            assertTrue(overloaded.isArray());
            assertEquals(0, overloaded.size());
            assertTrue(elapsedMs < 500, "过载请求应快速失败，实际耗时 " + elapsedMs + "ms");
            assertEquals(4, invocations.get(), "过载请求不应进入 Agent");

            releaseClassifications.countDown();
            for (Future<String> result : occupied) {
                assertEquals(1, objectMapper.readTree(
                        result.get(3, TimeUnit.SECONDS)
                ).size());
            }

            JsonNode recovered = objectMapper.readTree(classifier.classify(
                    "客服与客户的对话",
                    objectMapper.createObjectNode().put(KEY_PROBLEM, "恢复问题").toString()
            ));
            assertEquals(1, recovered.size());
            assertEquals(5, invocations.get());
        } finally {
            releaseClassifications.countDown();
            callers.shutdownNow();
        }
    }

    @Test
    void shouldKeepPermitsWhileTimedOutAgentsAreStillRunningThenRecover() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        CountDownLatch firstFourStarted = new CountDownLatch(4);
        CountDownLatch releaseTimedOutAgents = new CountDownLatch(1);
        CountDownLatch firstFourExited = new CountDownLatch(4);
        AtomicInteger invocations = new AtomicInteger();

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problem = extractProblem(invocation.getArgument(1));
                    invocations.incrementAndGet();
                    if (!problem.startsWith("超时问题")) {
                        return classificationResult(problem);
                    }

                    firstFourStarted.countDown();
                    try {
                        while (releaseTimedOutAgents.getCount() > 0) {
                            try {
                                releaseTimedOutAgents.await(20, TimeUnit.MILLISECONDS);
                            } catch (InterruptedException ignored) {
                                // Simulate a downstream call that ignores interruption.
                            }
                        }
                        return classificationResult(problem);
                    } finally {
                        firstFourExited.countDown();
                    }
                });

        LlmProblemClassifier classifier = newClassifier(
                agent,
                new ProblemClassifyNormalizer(objectMapper),
                Duration.ofMillis(60),
                Duration.ofMillis(120)
        );
        ExecutorService callers = Executors.newFixedThreadPool(4);
        List<Future<String>> timedOutCalls = new ArrayList<>();
        for (int index = 1; index <= 4; index++) {
            String problem = "超时问题" + index;
            timedOutCalls.add(callers.submit(() -> classifier.classify(
                    "客服与客户的对话",
                    objectMapper.createObjectNode().put(KEY_PROBLEM, problem).toString()
            )));
        }

        try {
            assertTrue(firstFourStarted.await(3, TimeUnit.SECONDS));
            for (Future<String> call : timedOutCalls) {
                JsonNode result = objectMapper.readTree(call.get(2, TimeUnit.SECONDS));
                assertTrue(result.isArray());
                assertEquals(0, result.size());
            }

            JsonNode stillOverloaded = objectMapper.readTree(classifier.classify(
                    "客服与客户的对话",
                    objectMapper.createObjectNode().put(KEY_PROBLEM, "不得进入Agent").toString()
            ));
            assertEquals(0, stillOverloaded.size());
            assertEquals(4, invocations.get(), "超时任务真实退出前不得提前释放许可");

            releaseTimedOutAgents.countDown();
            assertTrue(firstFourExited.await(3, TimeUnit.SECONDS));

            JsonNode recovered = objectMapper.readTree(classifier.classify(
                    "客服与客户的对话",
                    objectMapper.createObjectNode().put(KEY_PROBLEM, "恢复问题").toString()
            ));
            assertEquals(1, recovered.size());
            assertEquals(5, invocations.get());
        } finally {
            releaseTimedOutAgents.countDown();
            callers.shutdownNow();
        }
    }

    private LlmProblemClassifier newClassifier(
            SingleProblemClassifyWithRagAgent agent,
            ProblemClassifyNormalizer normalizer) {
        LlmProblemClassifier classifier =
                new LlmProblemClassifier(agent, normalizer, objectMapper);
        classifiers.add(classifier);
        return classifier;
    }

    private LlmProblemClassifier newClassifier(
            SingleProblemClassifyWithRagAgent agent,
            ProblemClassifyNormalizer normalizer,
            Duration admissionTimeout,
            Duration taskTimeout) {
        LlmProblemClassifier classifier = new LlmProblemClassifier(
                agent,
                normalizer,
                objectMapper,
                admissionTimeout,
                taskTimeout
        );
        classifiers.add(classifier);
        return classifier;
    }

    private String extractProblem(String oneProblemJson) throws Exception {
        return objectMapper.readTree(oneProblemJson).path(KEY_PROBLEM).asText();
    }

    private String problemsJson(String... problems) throws Exception {
        ArrayNode array = objectMapper.createArrayNode();
        for (String problem : problems) {
            ObjectNode item = objectMapper.createObjectNode();
            item.put(KEY_PROBLEM, problem);
            array.add(item);
        }
        return objectMapper.writeValueAsString(array);
    }

    private String classificationResult(String problem) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put(KEY_TARGET_PROBLEM, problem);
        result.put("问题大类编号", "05");
        result.put("问题小类编号", "001");
        result.put("confidence", "high");
        ArrayNode array = objectMapper.createArrayNode();
        array.add(result);
        return array.toString();
    }
}
