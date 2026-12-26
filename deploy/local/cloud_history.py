"""Check isolated ECS replay through IF-B-03 and the local team database."""
import time,json,httpx
from datetime import UTC
from collections import Counter
from monitor.infrastructure.observations import TestRuns
from monitor.replay import Catalog,ResourceClient
from resource_scope import catalog as read_catalog, opened
from settings import COMPUTE
from vision_link import Vision,RemoteWorker,version

def check(s,stop):
 # Archive inference has its own short-lived SSH session. Live sampling never waits for a 20-frame job.
 archive=Vision()
 archive.provisioned=True
 try:
  with httpx.Client(base_url="http://127.0.0.1:38382",trust_env=False,timeout=10) as client:
   return _check(s,client,stop,archive)
 finally:archive.close()

def _check(s,client,stop,archive):
 here,run,day,uid=s.here,s.run,s.day,s.uid
 base,db,cat,media,layouts=s.base,s.db,s.catalog,s.media,s.layouts
 ticket,log,resource_ticket,binding=s.ticket,s.log,s.resource_ticket,s.binding
 output=here/(run+'.ecs-history.json')
 worker=RemoteWorker(stop,archive)
 runs=TestRuns(db)
 catalog=Catalog.read(cat).media
 def call(path,who='d',payload=None,params=None,expected=(200,0)):
    trace=uid()
    headers={'Authorization':'Bearer '+ticket(who),'X-Trace-Id':trace}
    if payload:headers['Idempotency-Key']=uid()
    r=client.request('POST' if payload else 'GET','/api/v1/monitor/'+path,headers=headers,json=payload,params=params)
    doc=r.json()
    assert (r.status_code,doc['code'])==expected and doc['traceId']==trace,(path,r.status_code,doc['code'])
    return doc['data']
 count=20
 items=['L08','S01','L07','L01','L02','L03','L04','L05','L06','S02']
 report=json.loads(output.read_bytes()) if output.is_file() else {}
 if any(rec.get('release')!=version for rec in report.values()):report={}
 total=sum(len(v['frames'])*len(layouts[v['room']]['seats']) for v in report.values())
 with httpx.Client(base_url=base,trust_env=False,headers={'Authorization':'Bearer '+resource_ticket}) as resource:
  listing=read_catalog(resource,day.isoformat())
  eligible=opened(listing)
  items=[ref for ref in items if media[ref]['room_id'] in eligible]
  monitored={media[ref]['room_id'] for ref in items}
  log('IF-A-01',total=len(listing),available=len(eligible),with_media=len(monitored),without_media=len(eligible-monitored),clips=len(items))
  if not items:return False
  assert len(items)==len(monitored)
  for ref in items:
   if stop.is_set() or s.done.is_set() or (here/'STOP.txt').exists():return False
   if ref in report:continue
   room=media[ref]['room_id']
   p=dict(roomId=room,date=day.isoformat(),slot='S3',layoutVersion=binding['media'][ref]['layout_version'],source='REPLAY',inputKind='VIDEO',mediaRef=ref,cameraId=media[ref]['camera_id'])
   receipt=call('tasks',None,p)
   tid=int(receipt['taskId'])
   assert receipt['status']=='PENDING'
   log('IF-B-05',media=ref,task=tid,room=room,status='PENDING')
   start=time.monotonic()
   worker.run(runs,ResourceClient(resource),catalog,tid,count=count)
   elapsed=time.monotonic()-start
   with db.transaction() as c:
    c.execute("""SELECT t.status,s.session_id,o.sample_no,o.capture_time,o.media_ms,o.pos_id,o.state,o.valid FROM monitoring_task t JOIN monitoring_session s USING(task_id) JOIN seat_observation o USING(session_id) WHERE t.task_id=%s ORDER BY o.sample_no,o.pos_id""",(tid,))
    rows=c.fetchall()
   size=len(layouts[room]['seats'])
   assert len(rows)==count*size and all(r['status']=='DONE' for r in rows)
   prefix='rooms/'+room+'/states/'
   frames=[]
   for n in range(count):
    batch=rows[n*size:(n+1)*size]
    one=batch[0]
    assert one['sample_no']==n and one['media_ms']//30000==n
    at=one['capture_time'].replace(tzinfo=UTC).isoformat(timespec='milliseconds')
    current=call(prefix+'history',params={'at':at})['items']
    # A single ECS capture may legitimately be both SIMULATED and REPLAY.
    current=[item for item in current if item['source']=='REPLAY' and item['sessionId']==str(one['session_id'])]
    assert len(current)==1
    frame=current[0]
    assert frame['source']=='REPLAY' and frame['sessionId']==str(one['session_id']) and frame['modelVersion']==binding['modelVersion']
    assert {s['posId']:(s['state'],s['valid']) for s in frame['seats']}=={s['pos_id']:(s['state'],bool(s['valid'])) for s in batch}
    unlocated={p for p,k in binding['media'][ref]['positions'].items() if not k}
    assert all(s['state']=='UNKNOWN' for s in frame['seats'] if s['posId'] in unlocated),'unmapped seat state'
    frames.append(dict(at=at,media=one['media_ms'],frame=frame,preview=archive.pictures[ref,n],compute=COMPUTE))
   with db.transaction() as cur:
    cur.execute('SELECT COUNT(*) AS n FROM seat_current_state WHERE session_id=%s',(one['session_id'],))
    assert cur.fetchone()['n']==0
   total+=len(rows)
   report[ref]=dict(room=room,frames=frames,task=tid,release=version)
   pending=here/(run+'.ecs-history.tmp')
   pending.write_text(json.dumps(report),encoding='utf-8')
   pending.replace(output)
   log('IF-B-03',media=ref,task=tid,frames=count,seats_per_frame=size,last=dict(Counter(s['state'] for s in batch)),seconds=round(elapsed,2),history_matches_db=True,replay_isolated=True)
 with db.transaction() as c:
  ids=tuple(t['task'] for t in report.values())
  if not ids:return False
  c.execute("SELECT count(*) n FROM seat_observation o JOIN monitoring_session s USING(session_id) JOIN monitoring_task t USING(task_id) WHERE t.source='REPLAY' AND t.task_id IN ("+','.join(['%s']*len(ids))+")",ids)
  assert c.fetchone()['n']==total
  c.execute("SELECT count(*) n FROM monitoring_event e JOIN monitoring_session s USING(session_id) JOIN monitoring_task t USING(task_id) WHERE t.source='REPLAY'")
  assert c.fetchone()['n']==0
 log('History verified',source=COMPUTE,tasks=len(report),frames=len(report)*count,observations=total,history_consistent=True,replay_events=0)
 return len(report)==len(binding['media'])