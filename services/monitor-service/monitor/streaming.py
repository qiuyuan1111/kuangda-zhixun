"""B-06 回放和模拟序列。调用方只传已授权的本地素材，帧不进入 HTTP 或 Kafka。"""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path
from threading import Event
from time import monotonic

STEP = 30_000


@dataclass(frozen=True)
class SourceFrame:
    seq: int
    media_ms: int
    image: object


def mp4(path: Path, count=20):
    import cv2

    if not path.is_file() or path.suffix.lower() != ".mp4":
        raise ValueError("需要已登记的 MP4")
    cap = cv2.VideoCapture(str(path), cv2.CAP_FFMPEG, [cv2.CAP_PROP_N_THREADS, 2])
    try:
        if not cap.isOpened():
            raise OSError("无法打开素材")
        for n in range(count):
            target = n * STEP
            if n and not cap.set(cv2.CAP_PROP_POS_MSEC, target - 300):
                raise OSError("无法定位采样时刻")
            while cap.grab():
                media = round(cap.get(cv2.CAP_PROP_POS_MSEC))
                if media < target:
                    continue
                ok, image = cap.retrieve()
                if not ok or media >= target + STEP:
                    raise OSError("目标时段无有效帧")
                yield SourceFrame(round(cap.get(cv2.CAP_PROP_POS_FRAMES)) - 1, media, image)
                break
            else:
                raise OSError("素材不足一个采样周期")
    finally:
        cap.release()


def run_channels(sources, on_frame, stop=None, *, paced=True):
    """多个机位共享起点，各自在独立线程拉帧。单路失败不阻塞其他机位。"""
    if not sources:
        raise ValueError("缺少机位")
    stop = stop or Event()
    start = monotonic()
    origin = datetime.now(UTC)

    def run(camera, factory):
        n = 0
        previous = -1
        frames = iter(factory())
        try:
            while not stop.is_set():
                if paced and stop.wait(max(0, start + 30 * n - monotonic())):
                    break
                frame = next(frames, None)
                if frame is None:
                    break
                if frame.media_ms // STEP != n or frame.seq <= previous:
                    raise ValueError("重复、乱序或缺少采样")
                on_frame(camera, n, origin + timedelta(milliseconds=frame.media_ms), frame)
                previous = frame.seq
                n += 1
            return n
        finally:
            if hasattr(frames, "close"):
                frames.close()

    with ThreadPoolExecutor(max_workers=len(sources)) as pool:
        jobs = {cam: pool.submit(run, cam, source) for cam, source in sources.items()}
    return {cam: (job.exception() or job.result()) for cam, job in jobs.items()}


def processor(sequence, detect, publish):
    """每路使用独立 SeatSequence。detect 返回以布局位置标识为键的逐座观测。"""
    from .domain import Sample

    def process(camera, n, captured, frame):
        observations = detect(camera, frame.image)
        sample = Sample(n, frame.seq, captured, frame.media_ms, observations)
        seats = sequence.accept(sample)
        if seats is not None:
            publish(sample, seats)

    return process
