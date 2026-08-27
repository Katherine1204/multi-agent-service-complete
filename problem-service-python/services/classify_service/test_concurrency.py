import asyncio
import json
import sys
import threading
import types
import unittest
from unittest.mock import patch

from services.classify_service.app import main as classify_main


class ClassificationConcurrencyTest(unittest.TestCase):
    def problem_record(self, problem: str) -> dict[str, str]:
        return {
            classify_main.KEY_PROBLEM: problem,
            classify_main.KEY_RAW_SUMMARY: f"{problem}摘要",
            classify_main.KEY_EXPLAIN: f"{problem}解释",
        }

    def classification_record(self, problem: str) -> dict[str, str]:
        return {
            classify_main.KEY_TARGET_PROBLEM: problem,
            classify_main.KEY_MAJOR_CODE: "05",
            classify_main.KEY_MAJOR_NAME: "费用类",
            classify_main.KEY_MINOR_CODE: "003",
            classify_main.KEY_MINOR_NAME: "长期费用类",
            classify_main.KEY_ANSWER: "",
            classify_main.KEY_RAW_SUMMARY: f"{problem}摘要",
            classify_main.KEY_EXPLAIN: f"{problem}解释",
            classify_main.KEY_CONFIDENCE: "high",
            classify_main.KEY_CONFIDENCE_REASON: "",
        }

    def test_mock_classification_runs_problems_concurrently_and_keeps_input_order(self) -> None:
        barrier = threading.Barrier(2)
        second_started = threading.Event()
        counter_lock = threading.Lock()
        active = 0
        max_active = 0

        def retrieve(query: str) -> list[classify_main.RetrievalHit]:
            nonlocal active, max_active
            problem = query.splitlines()[0]
            with counter_lock:
                active += 1
                max_active = max(max_active, active)
            try:
                barrier.wait(timeout=3)
                if problem == "问题一":
                    if not second_started.wait(timeout=3):
                        raise TimeoutError("第二个问题未并发进入分类")
                else:
                    second_started.set()
                return []
            finally:
                with counter_lock:
                    active -= 1

        problems = [
            self.problem_record("问题一"),
            self.problem_record("问题二"),
        ]
        with patch.object(
            classify_main.KNOWLEDGE_RETRIEVER,
            "retrieve",
            side_effect=retrieve,
        ):
            results, traces = classify_main.mock_classify("", problems)

        self.assertGreaterEqual(max_active, 2)
        self.assertEqual(
            ["问题一", "问题二"],
            [item[classify_main.KEY_TARGET_PROBLEM] for item in results],
        )
        self.assertEqual(
            ["问题一", "问题二"],
            [trace["problem"] for trace in traces],
        )

    def test_hf_classification_batches_model_inputs_and_keeps_input_order(self) -> None:
        classifier = classify_main.HFClassifier()
        generated_batches: list[list[str]] = []

        def generate_raw_batch(
            _info: str,
            prepared_batch: list[classify_main.PreparedClassification],
        ) -> list[str]:
            problems = [
                prepared.problem_item[classify_main.KEY_PROBLEM]
                for prepared in prepared_batch
            ]
            generated_batches.append(problems)
            return [
                json.dumps(
                    [self.classification_record(problem)],
                    ensure_ascii=False,
                )
                for problem in problems
            ]

        problems = [
            self.problem_record("问题一"),
            self.problem_record("问题二"),
            self.problem_record("问题三"),
        ]
        with (
            patch.object(classify_main.KNOWLEDGE_RETRIEVER, "retrieve", return_value=[]),
            patch.object(classifier, "ensure_loaded", return_value=None),
            patch.object(
                classifier,
                "_generate_raw_batch",
                side_effect=generate_raw_batch,
            ),
        ):
            results, traces = classifier.classify("", problems)

        self.assertEqual(
            [["问题一", "问题二"], ["问题三"]],
            generated_batches,
        )
        self.assertEqual(
            ["问题一", "问题二", "问题三"],
            [item[classify_main.KEY_TARGET_PROBLEM] for item in results],
        )
        self.assertEqual(
            ["问题一", "问题二", "问题三"],
            [trace["problem"] for trace in traces],
        )

    def test_hf_model_generation_is_serialized_across_requests(self) -> None:
        classifier = classify_main.HFClassifier()
        release_generation = threading.Event()
        first_generate_started = threading.Event()
        second_generate_started = threading.Event()
        callers_ready = threading.Barrier(3)
        counter_lock = threading.Lock()
        active = 0
        max_active = 0
        generate_calls = 0
        failures: list[BaseException] = []

        class FakeInputIds:
            def __init__(self, batch_size: int) -> None:
                self.shape = (batch_size, 2)

        class FakeTokenizer:
            pad_token_id = 0
            eos_token_id = 0

            def apply_chat_template(self, conversations, **_kwargs):
                return {"input_ids": FakeInputIds(len(conversations))}

            def decode(self, tokens, **_kwargs):
                return str(tokens[-1])

        class FakeModel:
            def generate(self, **inputs):
                nonlocal active, max_active, generate_calls
                with counter_lock:
                    active += 1
                    generate_calls += 1
                    max_active = max(max_active, active)
                    if generate_calls == 1:
                        first_generate_started.set()
                    else:
                        second_generate_started.set()
                try:
                    if not release_generation.wait(timeout=3):
                        raise TimeoutError("模型生成未被测试释放")
                    batch_size = inputs["input_ids"].shape[0]
                    return [
                        [1, 2, 100 + index]
                        for index in range(batch_size)
                    ]
                finally:
                    with counter_lock:
                        active -= 1

        class FakeNoGrad:
            def __enter__(self):
                return self

            def __exit__(self, _exc_type, _exc, _traceback):
                return False

        fake_torch = types.SimpleNamespace(
            cuda=types.SimpleNamespace(is_available=lambda: False),
            no_grad=FakeNoGrad,
        )
        classifier._loaded = True
        classifier._tokenizer = FakeTokenizer()
        classifier._model = FakeModel()

        def call_model(problem: str) -> None:
            try:
                callers_ready.wait(timeout=3)
                classifier._generate_raw_batch(
                    "",
                    [
                        classify_main.PreparedClassification(
                            problem_item=self.problem_record(problem),
                            hits=[],
                            query=problem,
                        )
                    ],
                )
            except BaseException as exc:
                failures.append(exc)

        callers = [
            threading.Thread(target=call_model, args=("问题一",), daemon=True),
            threading.Thread(target=call_model, args=("问题二",), daemon=True),
        ]
        with patch.dict(sys.modules, {"torch": fake_torch}):
            for caller in callers:
                caller.start()
            callers_ready.wait(timeout=3)
            try:
                self.assertTrue(first_generate_started.wait(timeout=3))
                self.assertFalse(
                    second_generate_started.wait(timeout=0.3),
                    "共享模型不应同时执行两个 generate",
                )
            finally:
                release_generation.set()
            for caller in callers:
                caller.join(timeout=3)

        self.assertEqual([], failures)
        self.assertTrue(all(not caller.is_alive() for caller in callers))
        self.assertEqual(2, generate_calls)
        self.assertEqual(1, max_active)

    def test_hf_batch_failure_retries_individually_and_keeps_order(self) -> None:
        classifier = classify_main.HFClassifier()
        generated_batches: list[list[str]] = []

        def generate_raw_batch(
            _info: str,
            prepared_batch: list[classify_main.PreparedClassification],
        ) -> list[str]:
            problems = [
                prepared.problem_item[classify_main.KEY_PROBLEM]
                for prepared in prepared_batch
            ]
            generated_batches.append(problems)
            if len(problems) > 1:
                raise RuntimeError("simulated CUDA out of memory")
            return [
                json.dumps(
                    [self.classification_record(problems[0])],
                    ensure_ascii=False,
                )
            ]

        problems = [
            self.problem_record("问题一"),
            self.problem_record("问题二"),
        ]
        with (
            patch.object(classify_main.SETTINGS, "max_retries", 1),
            patch.object(classify_main.KNOWLEDGE_RETRIEVER, "retrieve", return_value=[]),
            patch.object(classifier, "ensure_loaded", return_value=None),
            patch.object(
                classifier,
                "_generate_raw_batch",
                side_effect=generate_raw_batch,
            ),
        ):
            results, traces = classifier.classify("", problems)

        self.assertEqual(
            [["问题一", "问题二"], ["问题一"], ["问题二"]],
            generated_batches,
        )
        self.assertEqual(
            ["问题一", "问题二"],
            [item[classify_main.KEY_TARGET_PROBLEM] for item in results],
        )
        self.assertEqual(
            ["问题一", "问题二"],
            [trace["problem"] for trace in traces],
        )

    def test_hf_empty_object_output_retries_instead_of_creating_fake_record(self) -> None:
        classifier = classify_main.HFClassifier()
        generated_outputs = [
            ["{}"],
            [
                json.dumps(
                    [self.classification_record("问题一")],
                    ensure_ascii=False,
                )
            ],
        ]

        with (
            patch.object(classify_main.SETTINGS, "max_retries", 1),
            patch.object(classify_main.KNOWLEDGE_RETRIEVER, "retrieve", return_value=[]),
            patch.object(classifier, "ensure_loaded", return_value=None),
            patch.object(
                classifier,
                "_generate_raw_batch",
                side_effect=lambda _info, _batch: generated_outputs.pop(0),
            ) as generate,
        ):
            results, traces = classifier.classify(
                "",
                [self.problem_record("问题一")],
            )

        self.assertEqual(2, generate.call_count)
        self.assertEqual("05", results[0][classify_main.KEY_MAJOR_CODE])
        self.assertNotIn("fallback", traces[0])

    def test_hf_repeated_empty_object_output_uses_existing_fallback(self) -> None:
        classifier = classify_main.HFClassifier()

        with (
            patch.object(classify_main.SETTINGS, "max_retries", 1),
            patch.object(classify_main.KNOWLEDGE_RETRIEVER, "retrieve", return_value=[]),
            patch.object(classifier, "ensure_loaded", return_value=None),
            patch.object(classifier, "_generate_raw_batch", return_value=["{}"]) as generate,
        ):
            results, traces = classifier.classify(
                "",
                [self.problem_record("问题一")],
            )

        self.assertEqual(2, generate.call_count)
        self.assertEqual("00", results[0][classify_main.KEY_MAJOR_CODE])
        self.assertEqual("000", results[0][classify_main.KEY_MINOR_CODE])
        self.assertTrue(traces[0]["fallback"])

    def test_bounded_executor_blocks_when_active_and_queue_capacity_are_full(self) -> None:
        executor = classify_main.BoundedExecutor(
            max_workers=1,
            max_queued_tasks=0,
            thread_name_prefix="test-backpressure",
        )
        first_started = threading.Event()
        release_first = threading.Event()
        second_submit_started = threading.Event()
        second_submit_returned = threading.Event()
        second_future = []

        def first_task() -> str:
            first_started.set()
            if not release_first.wait(timeout=3):
                raise TimeoutError("第一个任务未被测试释放")
            return "first"

        def submit_second() -> None:
            second_submit_started.set()
            second_future.append(executor.submit(lambda: "second"))
            second_submit_returned.set()

        try:
            first_future = executor.submit(first_task)
            self.assertTrue(first_started.wait(timeout=3))
            submitter = threading.Thread(target=submit_second, daemon=True)
            submitter.start()
            self.assertTrue(second_submit_started.wait(timeout=3))
            self.assertFalse(
                second_submit_returned.wait(timeout=0.3),
                "容量耗尽时 submit 应提供背压",
            )

            release_first.set()
            self.assertTrue(second_submit_returned.wait(timeout=3))
            submitter.join(timeout=3)
            self.assertEqual("first", first_future.result(timeout=3))
            self.assertEqual("second", second_future[0].result(timeout=3))
        finally:
            release_first.set()
            executor.shutdown(wait=True, cancel_futures=True)

    def test_bounded_executor_rejects_overload_then_recovers_without_leak(self) -> None:
        executor = classify_main.BoundedExecutor(
            max_workers=1,
            max_queued_tasks=0,
            thread_name_prefix="test-overload",
            submit_timeout_seconds=0.05,
        )
        first_started = threading.Event()
        release_first = threading.Event()

        def first_task() -> str:
            first_started.set()
            if not release_first.wait(timeout=3):
                raise TimeoutError("第一个任务未被测试释放")
            return "first"

        try:
            first_future = executor.submit(first_task)
            self.assertTrue(first_started.wait(timeout=3))
            with self.assertRaises(classify_main.ClassificationOverloadedError):
                executor.submit(lambda: "overloaded")

            release_first.set()
            self.assertEqual("first", first_future.result(timeout=3))
            self.assertEqual(
                "recovered",
                executor.submit(lambda: "recovered").result(timeout=3),
            )
        finally:
            release_first.set()
            executor.shutdown(wait=True, cancel_futures=True)

    def test_parallel_map_enforces_worker_limit_and_keeps_order(self) -> None:
        all_workers_started = threading.Event()
        release_workers = threading.Event()
        counter_lock = threading.Lock()
        active = 0
        max_active = 0
        completed: list[list[int]] = []
        failures: list[BaseException] = []

        def worker(value: int) -> int:
            nonlocal active, max_active
            with counter_lock:
                active += 1
                max_active = max(max_active, active)
                if active == 2:
                    all_workers_started.set()
            try:
                if not release_workers.wait(timeout=3):
                    raise TimeoutError("并发任务未被测试释放")
                return value * 10
            finally:
                with counter_lock:
                    active -= 1

        with classify_main.BoundedExecutor(
            max_workers=2,
            max_queued_tasks=0,
            thread_name_prefix="test-bounded",
        ) as executor:
            def run_map() -> None:
                try:
                    completed.append(
                        classify_main.parallel_map_ordered(
                            executor,
                            worker,
                            [1, 2, 3, 4, 5],
                        )
                    )
                except BaseException as exc:
                    failures.append(exc)

            runner = threading.Thread(target=run_map, daemon=True)
            runner.start()
            try:
                self.assertTrue(
                    all_workers_started.wait(timeout=3),
                    "两个 worker 未同时启动",
                )
                self.assertEqual(2, max_active)
            finally:
                release_workers.set()
            runner.join(timeout=3)

        self.assertFalse(runner.is_alive())
        self.assertEqual([], failures)
        self.assertEqual([[10, 20, 30, 40, 50]], completed)
        self.assertEqual(2, max_active)


class ClassificationRequestBoundaryTest(unittest.IsolatedAsyncioTestCase):
    async def test_request_admission_times_out_then_recovers_without_leak(self) -> None:
        slots = asyncio.BoundedSemaphore(1)
        first_started = threading.Event()
        release_first = threading.Event()

        def first_task() -> str:
            first_started.set()
            if not release_first.wait(timeout=3):
                raise TimeoutError("第一个请求未被测试释放")
            return "first"

        with patch.object(classify_main, "CLASSIFICATION_REQUEST_SLOTS", slots):
            first_call = asyncio.create_task(
                classify_main.run_blocking_classification(
                    first_task,
                    admission_timeout_seconds=0.2,
                    execution_timeout_seconds=2.0,
                )
            )
            self.assertTrue(await asyncio.to_thread(first_started.wait, 3))

            with self.assertRaises(classify_main.ClassificationOverloadedError):
                await classify_main.run_blocking_classification(
                    lambda: "overloaded",
                    admission_timeout_seconds=0.05,
                    execution_timeout_seconds=1.0,
                )

            release_first.set()
            self.assertEqual("first", await first_call)
            self.assertEqual(
                "recovered",
                await classify_main.run_blocking_classification(
                    lambda: "recovered",
                    admission_timeout_seconds=0.2,
                    execution_timeout_seconds=1.0,
                ),
            )

    async def test_execution_timeout_keeps_slot_until_worker_really_finishes(self) -> None:
        slots = asyncio.BoundedSemaphore(1)
        worker_started = threading.Event()
        release_worker = threading.Event()
        worker_finished = threading.Event()

        def blocked_task() -> str:
            worker_started.set()
            try:
                if not release_worker.wait(timeout=3):
                    raise TimeoutError("执行任务未被测试释放")
                return "finished"
            finally:
                worker_finished.set()

        with patch.object(classify_main, "CLASSIFICATION_REQUEST_SLOTS", slots):
            with self.assertRaises(
                classify_main.ClassificationExecutionTimeoutError
            ):
                await classify_main.run_blocking_classification(
                    blocked_task,
                    admission_timeout_seconds=0.2,
                    execution_timeout_seconds=0.05,
                )
            self.assertTrue(worker_started.is_set())

            with self.assertRaises(classify_main.ClassificationOverloadedError):
                await classify_main.run_blocking_classification(
                    lambda: "must-not-run",
                    admission_timeout_seconds=0.05,
                    execution_timeout_seconds=1.0,
                )

            release_worker.set()
            self.assertTrue(await asyncio.to_thread(worker_finished.wait, 3))
            await asyncio.sleep(0)
            self.assertEqual(
                "recovered",
                await classify_main.run_blocking_classification(
                    lambda: "recovered",
                    admission_timeout_seconds=0.2,
                    execution_timeout_seconds=1.0,
                ),
            )

    async def test_caller_cancellation_keeps_slot_until_worker_really_finishes(self) -> None:
        slots = asyncio.BoundedSemaphore(1)
        worker_started = threading.Event()
        release_worker = threading.Event()
        worker_finished = threading.Event()

        def blocked_task() -> str:
            worker_started.set()
            try:
                if not release_worker.wait(timeout=3):
                    raise TimeoutError("执行任务未被测试释放")
                return "finished"
            finally:
                worker_finished.set()

        with patch.object(classify_main, "CLASSIFICATION_REQUEST_SLOTS", slots):
            request_task = asyncio.create_task(
                classify_main.run_blocking_classification(
                    blocked_task,
                    admission_timeout_seconds=0.2,
                    execution_timeout_seconds=2.0,
                )
            )
            self.assertTrue(await asyncio.to_thread(worker_started.wait, 3))
            request_task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await request_task

            with self.assertRaises(classify_main.ClassificationOverloadedError):
                await classify_main.run_blocking_classification(
                    lambda: "must-not-run",
                    admission_timeout_seconds=0.05,
                    execution_timeout_seconds=1.0,
                )

            release_worker.set()
            self.assertTrue(await asyncio.to_thread(worker_finished.wait, 3))
            await asyncio.sleep(0.01)
            self.assertEqual(
                "recovered",
                await classify_main.run_blocking_classification(
                    lambda: "recovered",
                    admission_timeout_seconds=0.2,
                    execution_timeout_seconds=1.0,
                ),
            )

    async def test_endpoint_returns_503_and_retry_after_when_overloaded(self) -> None:
        async def reject_overload(*_args, **_kwargs):
            raise classify_main.ClassificationOverloadedError("full")

        with patch.object(
            classify_main,
            "run_blocking_classification",
            new=reject_overload,
        ):
            response = await classify_main.classify(
                object(),
                classify_main.ClassifyRequest(),
            )

        payload = json.loads(response.body)
        self.assertEqual(503, response.status_code)
        self.assertEqual("1", response.headers["retry-after"])
        self.assertEqual("classification_overloaded", payload["message"])
        self.assertEqual([], payload["data"])

    async def test_endpoint_returns_504_when_execution_times_out(self) -> None:
        async def reject_timeout(*_args, **_kwargs):
            raise classify_main.ClassificationExecutionTimeoutError("late")

        with patch.object(
            classify_main,
            "run_blocking_classification",
            new=reject_timeout,
        ):
            response = await classify_main.classify(
                object(),
                classify_main.ClassifyRequest(),
            )

        payload = json.loads(response.body)
        self.assertEqual(504, response.status_code)
        self.assertEqual("classification_timeout", payload["message"])
        self.assertEqual([], payload["data"])


if __name__ == "__main__":
    unittest.main()
