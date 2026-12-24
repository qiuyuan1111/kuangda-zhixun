"""Bootstrap D from IF-E-03 once in the isolated test DB. Never invent repair events."""
from datetime import datetime,timedelta
import httpx
def link(s):
 assert s.run.startswith('Local-teamcfg-') and s.host=='127.0.0.1'
 changed=0
 with httpx.Client(base_url='http://127.0.0.1:38385',trust_env=False,timeout=5) as http, s.admin_connect() as db,db.cursor() as cur:
  for room in sorted(s.layouts):
   r=http.get('/api/v1/governance/restrictions',params=dict(roomId=room,layoutVersion=1),
             headers={'Authorization':'Bearer '+s.services['D'],'X-Trace-Id':s.uid()})
   r.raise_for_status()
   j=r.json()
   data=j['data']
   assert j['code']==0 and data['roomId']==room and data['layoutVersion']==1 and data['snapshotVersion']>=1
   declared={seat['posId'] for seat in s.layouts[room]['seats']}
   assert isinstance(data['items'],list)
   assert all(it['posId'] in declared and type(it['restricted'])==bool for it in data['items'])
   restrictions={it['posId'] for it in data['items'] if it['restricted']}
   # Same watermark representation as D's JdbcProjectionEventStore.watermark.
   applied=datetime(1970,1,1)+timedelta(milliseconds=data['snapshotVersion'])
   db.begin()
   cur.execute('SELECT pos_id FROM campus_seatmap.seat_display_state WHERE room_id=%s AND layout_version=1 FOR UPDATE',(room,))
   assert {r[0] for r in cur.fetchall()}==declared
   for flag in (False,True):
    group=sorted(pos for pos in declared if (pos in restrictions)==flag)
    if group:
     cur.execute("UPDATE campus_seatmap.seat_display_state SET restricted=%s,restriction_at=%s WHERE room_id=%s AND layout_version=1 AND restriction_at IS NULL AND pos_id IN ("+','.join(['%s']*len(group))+')',[int(flag),applied,room,*group])
     changed+=cur.rowcount
   db.commit()
 s.log('D baseline read IF-E-03',positions_initialized=changed,rooms=len(s.layouts))