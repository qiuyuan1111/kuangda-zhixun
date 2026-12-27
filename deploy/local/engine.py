"""B TEST. Vision runs only inside the pinned ECS worker. REPLAY is history only."""
from datetime import UTC,datetime
import threading,time,httpx
from monitor.replay import ResourceClient
from monitor.domain import Task
from monitor.infrastructure.observations import TestRuns
from timeline import SnapshotGuard
from monitor.publishing import deliver
from settings import COMPUTE, LIVE
from vision_link import cloud,RemoteWorker,version
import cloud_history,verify_cloud
from resource_scope import catalog, opened
class Component:
 def __init__(self,s):
  self.s=s
  self.end=threading.Event()
  self.thread=None
  self.channels={}
  self.runs=TestRuns(s.db)
  self.worker=RemoteWorker(self.end)
  self.archive=None
  self.finished=False
  self.verified=False
  self.audit=None
  self.trials=0
  self.retry=0
  with s.lock:
   s.origins={}
   s.latest.clear()
  s.log('Observation provider',source=COMPUTE,release=version,automatic_fallback=False)
  self.todo=[]
  self.refs={}
  for ref,asset in sorted(s.binding['media'].items()):
   r=asset['room_id']
   if r in self.refs:raise ValueError('A room may have only one clip')
   self.refs[r]=ref
  if set(self.refs)!=set(s.layouts):raise ValueError('Unbound room')
 def close(self):
  self.end.set()
  if self.thread:self.thread.join(timeout=31)
  if self.archive:self.archive.join(timeout=26)
  if self.audit:self.audit.join(timeout=2)
  with cloud.lock:
   cloud.close()
   cloud.status='offline'
 def cross_check(self):
  if self.end.wait(2):return
  try:
   proof=verify_cloud.check()
   if proof:
    self.verified=True
    self.s.log('ECS verified',rooms=len(proof['rooms']),positions=sum(x['seats'] for x in proof['rooms'].values()),release=version)
   else:self.s.log('Waiting for simultaneous ECS results')
  except Exception as exc:self.s.error('ECS verification',exc)
 def history(self):
  try:self.finished=cloud_history.check(self.s,self.end)
  except Exception as e:
   if not self.end.is_set():self.s.error('ECS history',e)
  finally:self.retry=time.monotonic()+25
 def start(self):
  self.thread=threading.Thread(target=self.run,daemon=True)
  self.thread.start()
 def shutdown_room(self,r,status='DONE',*,rotating=False):
  ch=self.channels.pop(r,None)
  if ch:
   self.runs.finish(ch['tid'],ch['session'],status)
  if not rotating:
   with self.s.lock:self.s.latest.pop(r,None)
 def interrupted(self,r,reason):
  ch=self.channels.get(r)
  if not ch:
   with self.s.lock:self.s.latest.pop(r,None)
   return
  try:
   notice=ch['guard'].interrupt(reason,datetime.now(UTC))
   if notice:self.todo.append(notice['eventId'])
  except Exception as exc:self.s.error('interrupt '+r,exc)
  self.shutdown_room(r,'FAILED')
 def observe(self,r,resource,monitor,batch_id,frame):
  sample,diag,seats=frame
  epoch,seq=batch_id.split(":")
  turn=(epoch,int(seq)//20)
  s=self.s
  layout=resource.current_layout(r,s.uid(),datetime.now(s.tick.tzinfo),'S3')
  ch=self.channels.get(r)
  if ch and ch['turn']!=turn:
   self.shutdown_room(r,rotating=True)
   ch=None
  if ch is None:
   ref=self.refs[r]
   bind=self.worker.binding(ref)
   assert bind.room_id==r and layout.version==bind.layout_version and set(layout.positions)==set(bind.positions)
   spec=s.media['seq_'+ref]
   assert spec['source']=='SIMULATED' and spec['input_kind']=='SEQUENCE' and spec['camera_id']==bind.camera_id and spec['room_id']==r
   payload=dict(roomId=r,date=s.day.isoformat(),slot='S3',layoutVersion=bind.layout_version,source='SIMULATED',inputKind='SEQUENCE',mediaRef='seq_'+ref,cameraId=bind.camera_id)
   resp=monitor.post('/api/v1/monitor/tasks',json=payload,headers={'Authorization':'Bearer '+s.ticket(),'Idempotency-Key':s.uid(),'X-Trace-Id':s.uid()})
   if resp.status_code!=200:
    self.shutdown_room(r,'FAILED')
    s.log('IF-B-05 rejected',http=resp.status_code,code=resp.json().get('code'))
    return
   tid=int(resp.json()['data']['taskId'])
   task=Task(**self.runs.pending(tid),camera_id=bind.camera_id)
   assert task.source=='SIMULATED' and task.media_ref=='seq_'+ref
   session=self.runs.start(tid,task,s.binding['modelVersion'])
   self.channels[r]=ch=dict(tid=tid,ref=ref,session=session,bind=bind,turn=turn,guard=SnapshotGuard(s.db,session,layout.positions,sample.capture_time))
  if layout.version!=ch['bind'].layout_version or set(layout.positions)!=set(ch['bind'].positions):
   self.shutdown_room(r,'FAILED')
   return
  if self.end.is_set():return
  # Check approval after inference in case a room was closed during capture.
  current=resource.current_layout(r,s.uid(),datetime.now(s.tick.tzinfo),'S3')
  if current!=layout:
   self.shutdown_room(r,'FAILED')
   return
  event=ch['guard'].publish_snapshot(sample,seats,datetime.now(UTC))
  assert event and event['payload']['source']=='SIMULATED'
  body=event['payload']
  value=dict(ref=ch['ref'],room=r,media=sample.media_ms,at=body['captureTime'],session=str(ch['session']),n=sample.number,batch=batch_id,
             compute=COMPUTE,preview=diag['preview'],cloudTime=diag['captured'],elapsed=diag['elapsed'],release=version)
  s.log('Observation',source=COMPUTE,room=r,ref=ch['ref'],index=sample.number,batch=batch_id,ms=diag['elapsed'],captured=diag['captured'],at=body['captureTime'],image_sha=diag['preview'][:16])
  with s.lock:
   s.origins[(r,body['captureTime'])]=value
   if len(s.origins)>1600:s.origins.pop(next(iter(s.origins)))
  self.todo.append(event['eventId'])
  return value
 def flush(self):
  while self.todo and not self.end.is_set():
   if not deliver(self.s.db,self.s.brokers.producer,self.todo[0]):return
   self.todo.pop(0)
 def run(self):
  s=self.s
  while not s.units_ready and not self.end.wait(.6):pass
  try:
   with httpx.Client(base_url=s.base,trust_env=False,headers={'Authorization':'Bearer '+s.resource_ticket},timeout=7) as http, httpx.Client(base_url='http://127.0.0.1:38382',trust_env=False,timeout=8) as monitor:
    resource=ResourceClient(http)
    cursor=''
    cycle=0
    while not self.end.is_set():
     start=time.monotonic()
     selected=[]
     try:
      cloud.live_waiting.set()
      try:
       result=cloud.latest(cursor)
       if result is None:
        self.flush()
        self.end.wait(1)
        continue
       batch_id,batch=result
      except Exception as e:
       for r in list(self.channels):
        self.interrupted(r,'STREAM_LOST')
       self.flush()
       s.log('Provider unavailable',source=COMPUTE,kind=type(e).__name__,local_fallback=False)
       cursor=''
       self.end.wait(5)
       continue
      listed=catalog(http,s.day.isoformat())
      available=opened(listed)
      selected=sorted(available & self.refs.keys())
      with s.lock:s.room_scope=dict(catalog=len(listed),open=len(available),bound=len(self.refs),eligible=selected)
      for r in list(self.channels):
       if r not in selected:self.shutdown_room(r)
      published={}
      for r in selected:
       if self.end.is_set():break
       try:
        value=self.observe(r,resource,monitor,batch_id,batch[self.refs[r]])
        if value:published[r]=value
       except Exception as exc:
        s.error('frame '+r,exc)
        if exc.args and isinstance(exc.args[0],int):s.log('frame db code',code=exc.args[0])
        self.interrupted(r,'STREAM_LOST' if cloud.status=='offline' else 'INFERENCE_FAILED')
      # Publish the visible rooms together. Never mix generations during slow writes.
      with s.lock:
       s.latest.clear()
       s.latest.update(published)
      cursor=batch_id
      self.flush()
      with s.admin_connect() as db,db.cursor() as c:
       c.execute("SELECT COUNT(*),COUNT(DISTINCT room_id) FROM campus_seatmap.seat_display_state WHERE source='SIMULATED'")
       rows,rooms=c.fetchone()
      if (LIVE and len(self.channels)==len(self.refs) and not self.verified and not self.end.is_set() and not self.todo
          and self.trials<5 and not (self.audit and self.audit.is_alive())):
       self.trials+=1
       self.audit=threading.Thread(target=self.cross_check,daemon=True)
       self.audit.start()
      if (cloud.handshake.get('archive_ready') and not self.finished and time.monotonic()>=self.retry and self.channels and
          not (self.archive and self.archive.is_alive()) and cloud.status=='connected' and not self.end.is_set()):
       self.archive=threading.Thread(target=self.history,daemon=True)
       self.archive.start()
      s.log('Thirty-second sampling',cycle=cycle,batch=cursor,catalog=len(listed),opened=len(available),rooms=len(selected),active=len(self.channels),D_rows=rows,D_rooms=rooms,seconds=round(time.monotonic()-start,2),unsent=len(self.todo))
     except Exception as exc:s.error('engine',exc)
     finally:cloud.live_waiting.clear()
     cycle+=1
     self.end.wait(1)
  finally:
   cloud.live_waiting.clear()
   for r in list(self.channels):
    try:self.shutdown_room(r)
    except Exception as exc:s.error('end channel',exc)
