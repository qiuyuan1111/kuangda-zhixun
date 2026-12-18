"""B 的单路回调包装。适配器须自行设置 I/O 超时，静默停更另由 SessionGuard.tick 检查。"""

from datetime import UTC, datetime


def now():
    return datetime.now(UTC)


def guarded_source(factory, guard, *, clock=now):
    """包装 run_channels 的单路工厂。正常回放结束和主动关闭不会被当成断流。"""

    def read():
        try:
            frames = iter(factory())
        except Exception:
            guard.interrupt("STREAM_LOST", clock())
            raise
        try:
            while True:
                try:
                    frame = next(frames)
                except StopIteration:
                    break
                except Exception:
                    guard.interrupt("STREAM_LOST", clock())
                    raise
                yield frame
        finally:
            if hasattr(frames, "close"):
                frames.close()

    return read


def guarded_detector(detect, guard, *, clock=now):
    """只捕获推理适配器自身的失败，不把数据库、发布或下游错误误报为模型故障。"""

    def run(camera, image):
        try:
            return detect(camera, image)
        except Exception:
            guard.interrupt("INFERENCE_FAILED", clock())
            raise

    return run
