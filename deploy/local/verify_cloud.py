"""Read-only inspection of the ECS/recorded -> B -> Kafka -> D -> C data path using the actual 5396 API."""
from datetime import datetime,UTC
from pathlib import Path
from resource_scope import catalog, opened
import sys,time,hashlib,json,httpx

here=Path(__file__).resolve().parent
root=here.parents[1]
def check():
 if not __debug__:raise ValueError('Assertions required')
 port=5396
 with httpx.Client(base_url=f'http://127.0.0.1:{port}',trust_env=False,timeout=25) as http:
  st=http.get('/local/status').json()
  meta=json.loads((here/'active.json').read_bytes())
  assert st['run']==meta['run'] and st['visionMode'] =='ecs'
  if st.get('vision')!='connected' or st['active']!=10 or st['compute']!='ECS':
   return None
  assert not st['localFallback'] and st['clips']==10
  def api(endpoint,role,params=None):
   r=http.get('/api/v1/'+endpoint,headers={'X-Demo-Role':role},params=params)
   r.raise_for_status()
   d=r.json()
   assert d['code']==0
   return d['data']
  params=dict(date=st['date'],slot='S3')
  bindings=json.loads((root/'services/monitor-service/remote/bindings.json').read_bytes())
  expected={v['room_id'] for v in bindings['media'].values()}
  assert expected==set(st['latest']) and len(expected)==10 and {v['clip'] for v in st['latest'].values()}==set(bindings['media'])
  with httpx.Client(base_url=str(http.base_url),headers={'X-Demo-Role':'RESOURCE_ADMIN'},trust_env=False,timeout=20) as client:
   campus=catalog(client,st['date'])
  active=opened(campus)
  assert expected==active==set(campus)
  results={r['roomId']:r for r in api('search/rooms','STUDENT',params)['items']}
  assert expected==set(results)
  assert all(row['recommendableFree'] is None for r,row in results.items() if r not in expected)
  report=dict(mode=st['visionMode'],catalog=len(campus),opened=len(active),bound=len(expected),run=st['run'],at=datetime.now(UTC).isoformat(timespec='seconds'),release=st['release'],model=bindings['modelVersion'],rooms={})
  states={'UNKNOWN':'UNCONFIRMED','AVAILABLE':'FREE','OCCUPIED':'OCCUPIED','RESERVED_BY_ITEM':'RESERVED_BY_ITEM'}
  for r,snap in st['latest'].items():
   layout=api('resource/rooms/'+r+'/layout','RESOURCE_ADMIN')
   latest=api('monitor/rooms/'+r+'/states/latest','MONITOR_ADMIN')
   d=api('seatmap/rooms/'+r,'STUDENT',params)
   c=results[r]
   assert bindings['media'][snap['clip']]['room_id']==r and latest['modelVersion']==report['model']
   assert bindings['media'][snap['clip']]['camera_id']==latest['cameraId']
   assert latest['source']=='SIMULATED' and c['stale']=='FRESH'
   at=latest['captureTime']
   if not all(t and datetime.fromisoformat(t)==datetime.fromisoformat(at) for t in (snap['captureTime'],c['latestCaptureTime'],d['latestCaptureTime'])):
    return None
   def coord(it):return (round(float(it['y']),4),round(float(it['x']),4))
   coords={p['posId']:coord(p) for p in layout['seats']}
   bm={coords[p['posId']]:states[p['state']] if p['valid'] else 'UNCONFIRMED' for p in latest['seats']}
   dm={coord(p):p['displayState'] for p in d['seats']}
   assert len(bm)==len(dm)==len(coords)==len(latest['seats'])==len(d['seats'])
   assert bm==dm
   free=sum(p['displayState']=='FREE' and p.get('restricted') is False for p in d['seats'])
   assert c['recommendableFree']==free
   report['rooms'][r]=dict(clip=snap['clip'],captureTime=at,seats=len(bm),inferenceMs=snap['inferenceMs'],
      recommended=free,source=latest['source'],mediaMs=snap['mediaMs'])
  assert sum(r['seats'] for r in report['rooms'].values())==1209
  api('governance/tickets','GOVERNANCE_ADMIN',dict(page=1,pageSize=10))
  no_pic=http.get('/local/still',headers={'X-Demo-Role':'MONITOR_ADMIN'})
  assert no_pic.status_code==403
  assert http.get('/local/status').json()['run']==st['run']
  out=here/(meta['run']+'.ecs-verified.json')
  temp=out.with_suffix('.pending')
  temp.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf8')
  temp.replace(out)
  return report

if __name__=='__main__':
 try:
  v=check()
  print('10 rooms and 1209 seats verified' if v else 'Waiting for 10 fresh room frames and aligned C/D responses.')
  if not v:sys.exit(2)
 except Exception as exc:
  print('Results not confirmed:',type(exc).__name__)
  sys.exit(1)