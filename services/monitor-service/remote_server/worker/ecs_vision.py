"""Private ECS worker. The only input values are whitelisted clip IDs and sample ordinals."""
import base64,hashlib,json,os,sys,time,platform,traceback
from collections import OrderedDict
from datetime import datetime,timezone
from pathlib import Path
os.umask(0o077)
here=Path(__file__).resolve().parent
root=Path('/srv/seat-b')
assert os.geteuid()!=0 and platform.system()=='Linux' and here.parent==root
release='ab-4c6fb1431bd3ec'
sys.path.insert(0,str(root/release))
import cv2
cv2.setNumThreads(1)
from monitor.replay import Manifest,ReplayWorker
from monitor.vision import CalibratedView,Detector
from monitor.streaming import STEP
raw=(here/'bindings.json').read_bytes()
spec=Manifest.model_validate_json(raw)
assert set(spec.media)=={'L%02d'%v for v in range(1,9)}|{'S01','S02'}
worker=ReplayWorker(root,threads=3,testing=True)
assert worker.manifest.modelVersion==spec.modelVersion
assert all(worker.manifest.hashes.get(k)==v for k,v in spec.hashes.items())
# Camera IDs belong to the demo rooms. Calibration comes from the original clip registry.
origin=worker.manifest.media
assert len({a.room_id for a in spec.media.values()})==len(spec.media)
assert len({a.camera_id for a in spec.media.values()})==len(spec.media)
assert all((a.calibration,a.small)==(origin[ref].calibration,origin[ref].small) for ref,a in spec.media.items())
worker.manifest=spec
checked={}
views={}
preview=OrderedDict()
detector=None

def asset(name):
    if name not in checked:
        checked[name]=worker.checked(name)
    return checked[name]

def detect(ref):
    global detector
    binding=worker.binding(ref)
    slot=(origin[ref].camera_id,binding.calibration,binding.small)
    if slot not in views:
        v=CalibratedView(asset('models/'+slot[0]+'.npz'),*slot)
        views[slot]=v
    binding.validate_keys(views[slot].keys)
    if detector is None:
        detector=Detector(asset('models/general.onnx'),asset('models/person.onnx'),3)
    return views[slot]

def frame(ref,n):
    path=asset('videos/'+ref+'.mp4')
    cap=cv2.VideoCapture(str(path),cv2.CAP_FFMPEG,[cv2.CAP_PROP_N_THREADS,2])
    try:
        if not cap.isOpened():raise IOError('capture')
        target=n*STEP
        if n and not cap.set(cv2.CAP_PROP_POS_MSEC,target-300):raise IOError('seek')
        while cap.grab():
            ms=round(cap.get(cv2.CAP_PROP_POS_MSEC))
            if ms<target:continue
            ok,im=cap.retrieve()
            if not ok or ms>=target+STEP:raise IOError('sample')
            return im,ms,round(cap.get(cv2.CAP_PROP_POS_FRAMES))-1
        raise IOError('length')
    finally:cap.release()

def remember(ref,n,im,ms,seq):
    if im.shape[1]>1000:
        im=cv2.resize(im,(1000,round(im.shape[0]*1000/im.shape[1])),interpolation=cv2.INTER_AREA)
    ok,jpg=cv2.imencode('.jpg',im,[cv2.IMWRITE_JPEG_QUALITY,79])
    if not ok:raise IOError('encode')
    blob=jpg.tobytes()
    preview[ref,n]=(ms,seq,blob,hashlib.sha256(blob).hexdigest())
    preview.move_to_end((ref,n))
    while len(preview)>36:preview.popitem(last=False)

def handle(inp):
    op=inp['op']
    if op=='health':
        return dict(site='ECS',platform=platform.system(),clips=len(spec.media),runtime=release,
                    digest=hashlib.sha256(raw).hexdigest(),model=spec.modelVersion,clock=time.time())
    ref=inp['ref']
    n=inp['n']
    if ref not in spec.media or type(n)!=int or not 0<=n<20 or op not in ('infer','picture'):
        raise ValueError()
    started=time.perf_counter()
    if op=='infer':
        view=detect(ref)
        im,ms,seq=frame(ref,n)
        ts=datetime.now(timezone.utc).isoformat(timespec='milliseconds')
        outputs=worker.binding(ref).project(view.observe(im,detector))
        remember(ref,n,im,ms,seq)
        seats={pos:[bool(o.person) if o.person is not None else None,
                    bool(o.item) if o.item is not None else None,
                    float(o.confidence) if o.confidence is not None else None,
                    o.reason] for pos,o in outputs.items()}
        return dict(ref=ref,n=n,media=ms,seq=seq,captured=ts,preview=preview[ref,n][3],rows=seats,
                    elapsed=round(1000*(time.perf_counter()-started)),model=spec.modelVersion)
    if (ref,n) not in preview:
        im,ms,seq=frame(ref,n)
        remember(ref,n,im,ms,seq)
    ms,seq,blob,digest=preview[ref,n]
    return dict(ref=ref,n=n,media=ms,seq=seq,preview=digest,jpeg=base64.b64encode(blob).decode('ascii'))
for line in sys.stdin.buffer:
    if len(line)>480:break
    try:
        result=handle(json.loads(line))
        data=json.dumps(dict(ok=True,result=result),allow_nan=False,separators=(',',':'))
    except Exception as exc:
        location=traceback.extract_tb(exc.__traceback__)[-1]
        data=json.dumps(dict(ok=False,error=type(exc).__name__+'@'+Path(location.filename).name+'#'+str(location.lineno)))
    print(data,flush=True)