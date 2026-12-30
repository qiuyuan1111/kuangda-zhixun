"""Run the unmodified C, D, E service jars against the local A, B and isolated storage."""
import os,secrets,time,threading,base64,json,re,subprocess as sp
from pathlib import Path
from settings import JAVA as java
import subprocess as sp
def stop(p):
 if p is not None and p.poll() is None:
  p.terminate()
  try:p.wait(8)
  except sp.TimeoutExpired:p.kill();p.wait()
import httpx,jwt
from uuid import uuid4
HOST='http://127.0.0.1:'
class Component:
 def __init__(self,s):
  self.s=s
  self.end=threading.Event()
  self.procs={}
  if not hasattr(s,'accounts'):
   s.accounts={}
   s.signing=base64.b64encode(secrets.token_bytes(32)).decode()
   s.tokens={r:secrets.token_hex(22) for r in ['STUDENT','GOVERNANCE_ADMIN','MONITOR_ADMIN']}
   s.services={r:s.ticket(client) for r,client in [('C','recommendation-service'),('D','student-query-service'),('E','governance-service')]}
   ts=int(time.time())
   claims=dict(iss='b-local-smoke',aud='resource-local',sub='local-admin',iat=ts,nbf=ts,exp=ts+86400,jti=s.uid(),roles=['RESOURCE_ADMIN'],authVersion=1,sid=s.uid())
   s.tokens['RESOURCE_ADMIN']=jwt.encode(claims,s.key,algorithm='RS256',headers={'kid':s.kid})
  self.thread=None
  self.pump=None
  s.units_ready=False
 def databases(self):
  s=self.s
  with s.admin_connect() as db, db.cursor() as c:
   for mod in ['governance','seatmap','search']:
    name='campus_'+mod
    c.execute('CREATE DATABASE IF NOT EXISTS '+name+' CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin')
    c.execute('USE '+name)
    if mod not in s.accounts:
     config={}
     for role in ['migration','app']:
      usr=(mod+'_migration') if role=='migration' else ('svc_'+mod+'_app')
      pwd=secrets.token_hex(25)
      c.execute(f"CREATE USER '{usr}'@'%' IDENTIFIED BY '{pwd}'")
      priv='ALL' if role=='migration' else 'SELECT,INSERT,UPDATE,DELETE'
      c.execute('GRANT '+priv+' ON '+name+".* TO '"+usr+"'@'%'")
      config[role]=[usr,pwd]
     s.accounts[mod]=config
     if mod=='search':
      for f in sorted((s.repo/'database/search/migration').glob('V*.sql')):
       c.execute(f.read_text(encoding='utf8'))
       while c.nextset():pass
      c.execute('SHOW TABLES')
      s.log('C database',tables=len(c.fetchall()),scripts=3,mode='migration scripts; service uses HTTP upstreams')
   c.execute("USE campus_seatmap")
   c.execute("SHOW TABLES")
   if not c.fetchall():
    for sql in sorted((s.repo/'database/seatmap/migration').glob('V*.sql')):
     c.execute(sql.read_text(encoding='utf8'))
     while c.nextset():pass
   c.execute('SHOW TABLES')
   count=len(c.fetchall())
   s.log('D database',tables=count,mode='three SQL scripts; Flyway dependency test only')
   assert count>=7
 def settings(self,mod,num):
  s=self.s
  b=s.brokers
  app,pw=s.accounts[mod]['app'];migration,mig=s.accounts[mod]['migration']
  env={k:v for k,v in os.environ.items() if k.upper() in {'WINDIR','SYSTEMROOT','TEMP','TMP','PATH','USERPROFILE','APPDATA','LOCALAPPDATA','COMSPEC','SYSTEMDRIVE','PROGRAMDATA'}}
  env.update(SERVER_ADDRESS='127.0.0.1',SERVER_PORT=str(38380+num),SERVER_TOMCAT_THREADS_MAX='28',SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE='8',
   SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE='1',MYSQL_HOST='127.0.0.1',MYSQL_PORT=str(s.portdb),
   RESOURCE_BASE_URL=HOST+'38381',MONITOR_BASE_URL=HOST+'38382',GOVERNANCE_BASE_URL=HOST+'38385',
   KAFKA_BOOTSTRAP_SERVERS=b.bootstrap,SPRING_KAFKA_CONSUMER_AUTO_OFFSET_RESET='earliest',
   REDIS_HOST='127.0.0.1',REDIS_PORT=str(b.redis_port),REDIS_PASSWORD=b.redis_pass,
   LOGGING_LEVEL_ORG_APACHE_KAFKA='ERROR',LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_KAFKA='WARN',
   SPRING_FLYWAY_LOCATIONS='filesystem:'+(s.repo/('database/'+mod+'/migration')).as_posix(),
   FLYWAY_ENABLED='true',SPRING_FLYWAY_USER=migration,SPRING_FLYWAY_PASSWORD=mig)
  env[mod.upper()+'_DB_NAME']='campus_'+mod
  env[mod.upper()+'_DB_USER']=app
  env[mod.upper()+'_DB_PASSWORD']=pw
  if num==5:
   users={s.tokens['STUDENT']:dict(role='STUDENT',userId='student01'),s.tokens['GOVERNANCE_ADMIN']:dict(role='GOVERNANCE_ADMIN',userId='governor01')}
   for key in ('C','D'):users['['+s.services[key]+']']=dict(role='SERVICE_'+key,userId='local-service-'+key)
   env.update(GOVERNANCE_FEEDBACK_CONTEXT_KEY=s.signing,GOVERNANCE_SERVICE_TOKEN=s.services['E'],RESOURCE_ELIGIBILITY_BUDGET_MS='3000')
   data={'campus':{'governance':{'auth':{'tokens':users}}}}
  if num==4:
   users={s.tokens[r]:dict(role=r,operatorId={'STUDENT':'student01','MONITOR_ADMIN':'test-admin','GOVERNANCE_ADMIN':'governor01'}[r],sessionId=str(uuid4()),allowedRooms=sorted(s.layouts)) for r in ['STUDENT','MONITOR_ADMIN','GOVERNANCE_ADMIN']}
   data=dict(seatmap=dict(auth=dict(tokens=users)))
   env.update(SEATMAP_KAFKA_LAYOUT_CHANGED_GROUP='campus-d-layout-lab',SEATMAP_FEEDBACK_CONTEXT_KEY=s.signing,SEATMAP_SERVICE_TOKEN=s.services['D'],SEATMAP_KAFKA_LISTENER_AUTO_STARTUP='true',
    SEATMAP_HEALTH_DB_ENABLED='true',SEATMAP_HEALTH_REDIS_ENABLED='true',SEATMAP_UPSTREAM_BUDGET='PT3S')
  if num==3:
   env.update({k:v for k,v in os.environ.items() if k.upper().startswith('ASR_')})
   if os.environ.get('LLM_API_KEY','').strip():
    env.update({k:v for k,v in os.environ.items() if k.upper().startswith(('AGENT_','LLM_'))})
   manual_coordinates=json.loads((Path(__file__).resolve().parent/'geo_fixed.json').read_text(encoding='utf8'))
   data={'campus':{'search':{'auth':{'tokens':{s.tokens['STUDENT']:dict(role='STUDENT',operatorId='student01')}},
     'geo':{'enabled':True,'precomputeOnStartup':True,'apiKey':'','manualCoordinates':manual_coordinates}}}}
   env.update(UPSTREAM_RESOURCE_URL=HOST+'38381',UPSTREAM_MONITOR_URL=HOST+'38382',UPSTREAM_GOVERNANCE_URL=HOST+'38385',UPSTREAM_SERVICE_TOKEN=s.services['C'],
     GEO_ENABLED='true',GEO_PRECOMPUTE_ON_STARTUP='true',CACHE_HOT_NEAR_TTL_SECONDS='0',CACHE_HOT_FAR_TTL_SECONDS='0',CACHE_ELIGIBILITY_TTL_SECONDS='0',CACHE_RESTRICTION_TTL_SECONDS='0',
     CACHE_MONITOR_TTL_SECONDS='0',QUERY_TOTAL_BUDGET_MS='8000',UPSTREAM_READ_TIMEOUT_MS='4500',UPSTREAM_CONNECT_TIMEOUT_MS='800',OPEN_WEEK_CHECK_ENABLED='false')
  env['SPRING_APPLICATION_JSON']=json.dumps(data,separators=(',',':'))
  return env
 def spawn(self,mod,num):
  s=self.s
  jar=next((s.repo/('services/'+mod+'-service/target')).glob(mod+'-service-*-SNAPSHOT.jar'))
  env=self.settings(mod,num)
  p=sp.Popen([str(java),'-Dfile.encoding=UTF-8','-Duser.timezone=Asia/Shanghai','-Xmx400m','-Xms64m','-XX:ActiveProcessorCount=3','-jar',str(jar)],
       cwd=s.tmp,env=env,stdout=sp.PIPE,stderr=sp.STDOUT,creationflags=sp.CREATE_NO_WINDOW)
  self.procs[mod]=p
  def output():
   with (s.here/(mod+'-ten.log')).open('w',encoding='utf8') as f:
    for raw in p.stdout:
     line=raw.decode('utf-8','replace').strip()
     if not re.search('ERROR|WARN|Caused by|exception|failed|Started.*Application|Tomcat started|Successfully|Reason:|SQL State|Error Code|Message  |event|投影|拒绝',line,re.I):continue
     if re.search(r'password|token|secret|[Bb]earer |[Cc]ookie|[Jj][Ww][Tt]|eyJ|authorization|jdbc:|credentials|spring.application.json',line,re.I):continue
     line=re.sub('[0-9a-fA-F]{39,}','[redacted]',line)
     f.write(line[:520]+'\n');f.flush()
  threading.Thread(target=output,daemon=True).start()
 def launch(self):
  s=self.s
  try:
   self.databases()
   for mod,num in [('governance',5),('search',3),('seatmap',4)]:
    if self.end.is_set():return
    self.spawn(mod,num)
   with httpx.Client(trust_env=False,timeout=3) as c:
    for mod,num in [('governance',5),('search',3),('seatmap',4)]:
     for i in range(180):
      if self.end.is_set():return
      if self.procs[mod].poll() is not None:
       s.log('service exited',unit=mod)
       return
      try:
       if num==3:
        r=c.get(HOST+'38383/api/v1/search/rooms',params={'date':s.day.isoformat(),'slot':'S3'},headers={'Authorization':'Bearer '+s.tokens['STUDENT'],'X-Trace-Id':s.uid()},timeout=12)
        if r.status_code==200 and r.json().get('code')==0:
         s.log('C query check',total=r.json()['data']['total'])
         break
        s.log('C query error',http=r.status_code,code=r.json().get('code'))
        if i>=1:break
       else:
        r=c.get(HOST+str(38380+num)+'/actuator/health')
        if r.status_code==200 and r.json().get('status')=='UP':
         if num==5:
          import baseline
          baseline.initial(s)
         break
       if i%12==1:s.log('health pending',unit=mod,http=r.status_code)
      except (httpx.HTTPError,ValueError):pass
      self.end.wait(.6)
     else:raise TimeoutError(mod)
     s.log('startup probe',unit=mod,status=r.status_code)
   self.pump=threading.Thread(target=self.relay,daemon=True)
   self.pump.start()
   with s.admin_connect() as db,db.cursor() as cur:
    for mod in ('governance',):
     cur.execute('SELECT COUNT(*) FROM campus_'+mod+'.flyway_schema_history WHERE success=1 AND type="SQL"')
     s.log('Flyway validation',service=mod,count=cur.fetchone()[0])
    for j in range(90):
     if self.end.is_set():return
     cur.execute('SELECT COUNT(*) FROM campus_seatmap.layout_head')
     n=cur.fetchone()[0]
     if n==len(s.layouts):break
     self.end.wait(.55)
    s.log('D layout heads',received=n,expected=len(s.layouts))
   import first_snapshot
   first_snapshot.link(s)
   s.units_ready=True
  except Exception as exc:
   s.error('units startup',exc)
   if exc.args and isinstance(exc.args[0],int):s.log('units DB code',code=exc.args[0])
 def relay(self):
  s=self.s
  while not self.end.is_set():
   try:
    with s.admin_connect() as db,db.cursor() as c:
     while not self.end.is_set():
      for mod,kind,select,update in [
        ('resource','layout.changed',"SELECT event_id,topic_name,partition_key,payload_json,trace_id FROM campus_resource.outbox_event WHERE publish_status='PENDING' AND event_type='layout.changed' ORDER BY id","UPDATE campus_resource.outbox_event SET publish_status='SENT',published_at=UTC_TIMESTAMP(3) WHERE event_id=%s AND publish_status='PENDING'"),
        ('governance','restriction.changed',"SELECT event_id,topic,aggregate_key,payload,trace_id FROM campus_governance.outbox_event WHERE status='PENDING' AND event_type='restriction.changed' ORDER BY created_at,aggregate_version","UPDATE campus_governance.outbox_event SET status='PUBLISHED',published_at=UTC_TIMESTAMP(3) WHERE event_id=%s AND status='PENDING'")]:
       c.execute(select)
       rows=c.fetchall()
       for eid,topic,key,payload,trace in rows:
        msg=json.loads(payload)
        assert msg['eventId']==eid and msg['eventType']==kind
        s.brokers.producer.send(topic,key=key.encode(),value=payload.encode(),headers=[('traceId',trace.encode())]).get(timeout=6)
        c.execute(update,(eid,))
       if rows:s.log('outbox to Kafka',unit=mod,topic=rows[0][1],count=len(rows))
      self.end.wait(.7)
   except Exception as exc:
    s.error('outbox',exc)
    self.end.wait(4)
 def start(self):
  self.thread=threading.Thread(target=self.launch,daemon=True)
  self.thread.start()
 def close(self):
  self.end.set()
  if self.thread:self.thread.join(timeout=5)
  if self.pump:self.pump.join(timeout=5)
  for p in self.procs.values():stop(p)