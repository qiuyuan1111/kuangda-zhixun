"""固定十间教室五模块本机联调，使用隔离 MySQL 和临时 TEST 身份。"""
import os,sys,tempfile,secrets,json,socket,time,threading,subprocess as sp,hashlib,traceback
from pathlib import Path
from uuid import uuid4
from datetime import UTC,datetime,timedelta,timezone
from urllib.parse import urlsplit,parse_qs
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
import httpx,pymysql,jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from pymysql.constants import CLIENT
if not __debug__: raise RuntimeError("Run with assertions enabled")
here=Path(__file__).resolve().parent
from settings import JAVA,MODE,check,ensure_may_reset,ROOT as repo,MYSQL_PORT,MYSQL_ADMIN_USER,MYSQL_ADMIN_PASSWORD,REDIS_PORT,REDIS_PASSWORD,KAFKA_BOOTSTRAP
check()
svc=repo/'services/monitor-service'
sys.path.insert(0,str(svc))
os.environ['VERIFY_MODE']='teamcfg'
layouts=json.loads((here/'layouts.json').read_text(encoding='utf8'))
binding=json.loads((repo/'services/monitor-service/remote/bindings.json').read_text(encoding='utf8'))
from monitor.infrastructure.mysql import MySQL
host='127.0.0.1'
local=timezone(timedelta(hours=8))
def now(): return datetime.now(local)
def uid(): return str(uuid4())
run='Local-'+os.environ.get('VERIFY_MODE','smoke')+'-'+now().strftime('%Y%m%d-%H%M%S')+'-'+uid()[:6]
logfile=here/(run+'.jsonl')
def log(event,**kw):
 row={'time':now().isoformat(timespec='seconds'),'run_id':run,'event':event,**kw}
 with logfile.open('a',encoding='utf-8') as f: f.write(json.dumps(row,ensure_ascii=False)+'\n')
 print(event,kw,flush=True)
def port(n=0):
 with socket.socket() as s:
  s.bind((host,n));return s.getsockname()[1]
def stop(proc):
 if proc is not None and proc.poll() is None:
  proc.terminate()
  try:proc.wait(timeout=7)
  except sp.TimeoutExpired:proc.kill();proc.wait()
flags=sp.CREATE_NO_WINDOW
day=now().date()
tick=datetime.combine(day,datetime.min.time(),tzinfo=local)
bounds=[tick.isoformat(),(tick+timedelta(days=1)).isoformat()]
a_head='local-cloud-demo'
def start_resource(tmp,portdb,admin,auth):
 migration=secrets.token_hex(30)
 apppw=secrets.token_hex(30)
 with admin.cursor() as c:
  c.execute('CREATE DATABASE campus_resource CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin')
  c.execute(f"CREATE USER 'resource_migration'@'%' IDENTIFIED BY '{migration}'")
  c.execute("GRANT ALL ON campus_resource.* TO 'resource_migration'@'%'")
  c.execute(f"CREATE USER 'svc_resource_app'@'%' IDENTIFIED BY '{apppw}'")
  c.execute("GRANT SELECT,INSERT,UPDATE,DELETE ON campus_resource.* TO 'svc_resource_app'@'%'")
 awt=repo
 java=JAVA
 jar=awt/'services/resource-service/target/resource-service-0.1.0-SNAPSHOT.jar'
 fingerprint=hashlib.sha256(jar.read_bytes()).hexdigest()
 migrations=awt/'database/resource/migration'
 keep={'WINDIR','SYSTEMROOT','TEMP','TMP','PATH','USERPROFILE','APPDATA','LOCALAPPDATA','COMSPEC','SYSTEMDRIVE','PROGRAMDATA'}
 env={k:v for k,v in os.environ.items() if k.upper() in keep}
 access=tmp/'access'
 access.mkdir()
 env.update(SERVER_ADDRESS=host,SERVER_PORT='38381',MYSQL_HOST=host,MYSQL_PORT=str(portdb),RESOURCE_DB_NAME='campus_resource',RESOURCE_DB_USER='svc_resource_app',RESOURCE_DB_PASSWORD=apppw,
   FLYWAY_ENABLED='true',SPRING_FLYWAY_LOCATIONS='filesystem:'+migrations.as_posix(),SPRING_FLYWAY_USER='resource_migration',SPRING_FLYWAY_PASSWORD=migration,
   KAFKA_ENABLED='false',COLLECTOR_ENABLED='false',STORAGE_TYPE='local',STORAGE_LOCAL_ROOT=str(tmp/'storage'),REVIEW_OVERDUE_INITIAL_DELAY_MS='3600000',
   AUTH_ISSUER='b-local-smoke',AUTH_AUDIENCE='resource-local',AUTH_JWKS_URI=f'http://127.0.0.1:{auth.server_port}/api/v1/auth/jwks',
   SERVER_TOMCAT_ACCESSLOG_ENABLED='true',SERVER_TOMCAT_BASEDIR=str(tmp/'tomcat'),SERVER_TOMCAT_ACCESSLOG_DIRECTORY=str(access),SERVER_TOMCAT_ACCESSLOG_PATTERN='%{X-Trace-Id}i %m %U %s',SERVER_TOMCAT_ACCESSLOG_BUFFERED='false')
 proc=sp.Popen([str(java),'-Xmx512m','-Dfile.encoding=UTF-8','-jar',str(jar)],cwd=tmp,env=env,stdout=sp.PIPE,stderr=sp.STDOUT,creationflags=flags)
 messages=[]
 def watch():
  import re
  for raw in proc.stdout:
   txt=raw.decode('utf8','replace').strip()
   if re.search('Started ResourceServiceApplication|Tomcat started|Successfully applied|Successfully validated|Started .*Application in|Caused by:|APPLICATION FAILED|Reason:|Error Code |SQL State |Message    :',txt) and not re.search(r'password|secret|token|bearer|authorization|jdbc:|credential|Cookie|\.eyJ',txt,re.I):
    line=txt.replace(migration,'[hidden]').replace(apppw,'[hidden]')[:270]
    messages.append(line)
    print('A-JVM',line,flush=True)
 threading.Thread(target=watch,daemon=True).start()
 try:
  with httpx.Client(base_url='http://127.0.0.1:38381',trust_env=False,timeout=2) as cl:
   for k in range(160):
    assert proc.poll() is None,'A process exited'
    try:
     resp=cl.get('/actuator/health')
     if resp.status_code==200 and resp.json().get('status')=='UP':break
    except httpx.HTTPError:pass
    time.sleep(.4)
   else: raise AssertionError('A not ready on 38381')
  with admin.cursor() as c:
   c.execute("SELECT script,success FROM campus_resource.flyway_schema_history WHERE type='SQL' ORDER BY installed_rank")
   applied=list(c.fetchall())
   assert applied==[(p.name,1) for p in sorted(migrations.glob('V*.sql'))] and len(applied)==3
  log('A ready',SHA=a_head,jar_sha256=fingerprint,endpoint='127.0.0.1:38381/actuator/health',status=resp.status_code,health=resp.json()['status'],JPA='default validate',flyway=applied,messages=messages[:5],auth='temporary loopback JWKS, real signature verification')
  return proc
 except BaseException:
  stop(proc)
  raise
def seed_resource(admin):
 import re
 ts=int(time.time())
 claims=dict(iss='b-local-smoke',aud='resource-local',sub='local-admin',iat=ts,nbf=ts,exp=ts+600,jti=uid(),roles=['RESOURCE_ADMIN'],authVersion=1,sid=uid())
 token=jwt.encode(claims,key,algorithm='RS256',headers={'kid':kid})
 script=repo/'services/resource-service/scripts/seed_cumt_resources.py'
 # The isolated classroom integration registry is exactly the ten approved bindings.
 from resource_scope import catalog
 registry=json.loads(script.with_name('cumt_nanhu_rooms.json').read_bytes())['classrooms']
 all_rooms=set(layouts)
 assert len(all_rooms)==10 and all_rooms<={row['roomId'] for row in registry}
 notice_config=json.loads((here/'演示开放公告.json').read_bytes())
 assert notice_config['periodPair']=='3-4'
 listed=notice_config['rooms']
 assert len(set(listed))==len(listed) and set(listed)==all_rooms
 args=[sys.executable,'-B','-X','utf8',str(script),'--replay-layouts',str(here/'十路布局.json'),'--rooms',','.join(sorted(all_rooms)),'--apply','--base-url','http://127.0.0.1:38381']
 env={k:v for k,v in os.environ.items() if not k.lower().endswith('_proxy')}
 proc=sp.run(args,env=env|{'RESOURCE_ADMIN_TOKEN':token,'NO_PROXY':'127.0.0.1,localhost'},capture_output=True,encoding='utf8',creationflags=flags,timeout=420)
 if proc.returncode:
  safe=proc.stderr.replace(token,'').splitlines()
  for msg in safe[-4:]:
   if not re.search('secret|password|Bearer|Authorization|token|Cookie|eyJ',msg,re.I):print('Seed failed',msg[:250])
  raise AssertionError('A seeding failed')
 log('A-API-13/14/16',mode='--apply isolated loopback',rooms=len(all_rooms),bound=len(layouts),sha256=hashlib.sha256(script.read_bytes()).hexdigest())
 with httpx.Client(base_url='http://127.0.0.1:38381',trust_env=False,headers={'Authorization':'Bearer '+resource_ticket}) as cl:
  assert set(catalog(cl,day.isoformat()))==all_rooms
  for room,expected in layouts.items():
   response=cl.get('/api/v1/resource/rooms/'+room+'/layout',headers={'X-Trace-Id':uid()})
   assert response.status_code==200,('IF-A-03',room,response.status_code)
   actual=response.json()['data']
   assert actual['layoutVersion']==1 and actual['capacity']==len(expected['seats'])
   def coords(rows):return {p['posId']:(p['row'],p['col'],p['x'],p['y']) for p in rows}
   assert coords(actual['seats'])==coords(expected['seats']),room
 log('IF-A-03',readback=len(layouts),positions=sum(len(l['seats']) for l in layouts.values()),verified=True)
 date0=tick.astimezone(UTC).replace(tzinfo=None)
 date1=date0+timedelta(days=1)
 with admin.cursor() as c:
  c.execute('USE campus_resource')
  for b in sorted({r['buildingId'] for r in registry}):
   group=[r for r in sorted(listed) if r.split('-')[0]==b]
   taskid,notice,ver=uid(),uid(),uid()
   assert b in ('B1','B2','B3','B4','B5')
   c.execute(f"INSERT INTO collection_task(task_id,round_id,trigger_mode,source_type,target_date,term_code,academic_week,weekday,building_id,period_pair) VALUES(%s,'local-01','MANUAL_UPLOAD','ACADEMIC_EXCEL',%s,'2026-1',1,%s,'{b}','3-4')",(taskid,day,day.isoweekday()))
   c.execute(f"INSERT INTO notice(notice_id,notice_version,task_id,round_id,source_type,building_id,target_date,period_pair,status,captured_at,valid_from,valid_to,review_due_at,content_sha256,rule_version,total_row_count) VALUES (%s,%s,%s,'local-01','ACADEMIC_EXCEL','{b}',%s,'3-4','PUBLISHED',%s,%s,%s,%s,%s,'RULE-2026-V1.0',%s)",(notice,ver,taskid,day,date0,date0,date1,date0+timedelta(hours=1),hashlib.sha256(json.dumps(group).encode()).hexdigest(),len(group)))
   c.execute(f"INSERT INTO notice_scope_state(building_id,target_date,period_pair,active_notice_id,active_notice_version,active_source_type,active_captured_at,active_valid_from,active_valid_to,source_status) VALUES('{b}',%s,'3-4',%s,%s,'ACADEMIC_EXCEL',%s,%s,%s,'VALID')",(day,notice,ver,date0,date0,date1))
   for room in group:
    c.execute("INSERT INTO room_slot_eligibility(room_id,target_date,period_pair,listed_available,notice_id,notice_version,source_type,captured_at,valid_from,valid_to) VALUES(%s,%s,'3-4',1,%s,%s,'ACADEMIC_EXCEL',%s,%s,%s)",(room,day,notice,ver,date0,date0,date1))
  c.execute('USE campus_monitor')
 log('A demo notice',catalog=len(all_rooms),opened=len(listed),bound=len(layouts),matched=len(set(layouts)&set(listed)))
key=rsa.generate_private_key(public_exponent=65537,key_size=2048)
kid=uid()
public=json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(key.public_key()))|dict(kid=kid,alg='RS256',use='sig')
hits=[]
shared_test=os.environ.get('VERIFY_MODE')=='teamcfg'
class TestKeys(BaseHTTPRequestHandler):
 def log_message(self,*args):pass
 def do_GET(self):
  uri=urlsplit(self.path);p=uri.path
  if p in ('/test-jwks','/api/v1/auth/jwks'):
   result=dict(keys=[public])
  else:return self.send_error(404)
  hits.append(p)
  raw=json.dumps(result).encode()
  self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(raw)));self.end_headers();self.wfile.write(raw)
def ticket(client=None):
 ts=int(time.time())
 claims=dict(iss='b-local-smoke',aud='b-api-local',sub=client or 'test-admin',iat=ts,nbf=ts,exp=ts+86400,jti=uid())
 if client:
  claims.update(clientId=client,tokenType='SERVICE',scope='read replay')
  if shared_test:claims.update(aud='b-svc-local')
  if client in ('student-query-service','recommendation-service','governance-service'):claims.update(aud=['b-svc-local','resource-local'],scope='resource.read read replay')
  if client=='monitor-service':claims.update(aud='resource-local',scope='resource.read')
 else:claims.update(roles=['MONITOR_ADMIN'],authVersion=1,sid=uid())
 return jwt.encode(claims,key,algorithm='RS256',headers={'kid':kid})
if shared_test:
 resource_ticket=ticket('monitor-service')
def start_brokers():
    from kafka import KafkaProducer
    from kafka.admin import KafkaAdminClient, NewTopic

    names = [
        "campus." + t + ".v1"
        for t in ["layout.changed", "seat.state.published", "monitor.invalid", "restriction.changed", "room.eligibility.changed"]
    ]
    admin = None
    for j in range(20):
        try:
            admin = KafkaAdminClient(
                bootstrap_servers=KAFKA_BOOTSTRAP,
                request_timeout_ms=4500,
                api_version_auto_timeout_ms=2800,
            )
            break
        except Exception:
            if j == 19:
                raise RuntimeError("Kafka 未就绪，请先运行 docker compose up -d")
            time.sleep(0.6)
    try:
        existing = set(admin.list_topics())
        new = [NewTopic(x, 1, 1) for x in names if x not in existing]
        if new:
            admin.create_topics(new, timeout_ms=12000)
        topics = sorted(set(names) | existing)
        producer = KafkaProducer(
            bootstrap_servers=KAFKA_BOOTSTRAP, acks="all", max_block_ms=5000
        )
        return producer, topics
    finally:
        admin.close()


def run_local(tmp):
    if os.getenv("VERIFY_MODE") in ("teamcfg", "http"):
        port(38382)
    log("Package", scope="10 fixed demo rooms, remote cloud recognition, temporary TEST identity", mode=MODE)
    assert shared_test and port(38381) == 38381
    portdb = MYSQL_PORT
    app = a_proc = admin = auth = producer = None
    for n in (38383, 38384, 38385, 5396):
        port(n)
    try:
        for _ in range(40):
            try:
                admin = pymysql.connect(
                    host=host,
                    port=portdb,
                    user=MYSQL_ADMIN_USER,
                    password=MYSQL_ADMIN_PASSWORD,
                    connect_timeout=2,
                    autocommit=True,
                    charset="utf8mb4",
                    client_flag=CLIENT.MULTI_STATEMENTS,
                )
                break
            except pymysql.OperationalError as exc:
                if exc.args[0] not in (2003, 2013):
                    raise
                time.sleep(0.5)
        assert admin is not None, "MySQL 未就绪，请先运行 docker compose up -d"
        schemas = ["campus_resource", "campus_monitor", "campus_search", "campus_seatmap", "campus_governance"]
        with admin.cursor() as c:
            c.execute("SELECT VERSION()")
            ver = c.fetchone()[0]
            assert ver.startswith("8.")
            c.execute("SELECT SCHEMA_NAME FROM information_schema.SCHEMATA")
            existing = sorted({row[0] for row in c.fetchall()} & set(schemas))
            allow_reset = os.environ.get("LOCAL_ALLOW_RESET") == "1"
            ensure_may_reset(existing, allow_reset)
            if not existing and not allow_reset:
                pass
            for schema in schemas:
                c.execute("DROP DATABASE IF EXISTS " + schema)
            for usr in (
                "resource_migration",
                "svc_resource_app",
                "monitor_migration",
                "svc_monitor_app",
                "governance_migration",
                "svc_governance_app",
                "seatmap_migration",
                "svc_seatmap_app",
                "search_migration",
                "svc_search_app",
            ):
                for h in ("%", "127.0.0.1", "localhost"):
                    c.execute("DROP USER IF EXISTS '" + usr + "'@'" + h + "'")
        log("Docker MySQL", version=ver, host=host, port=portdb, mode="Docker Compose loopback")
        pw = secrets.token_hex(30)
        with admin.cursor() as c:
            c.execute("CREATE DATABASE campus_monitor CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin")
            c.execute("USE campus_monitor")
            sql = sorted((repo / "database/monitor/migration").glob("V*.sql"))
            assert len(sql) == 3
            for f in sql:
                c.execute(f.read_text(encoding="utf8"))
                while c.nextset():
                    pass
            c.execute(f"CREATE USER 'svc_monitor_app'@'%' IDENTIFIED BY '{pw}'")
            c.execute("GRANT SELECT,INSERT,UPDATE,DELETE ON campus_monitor.* TO 'svc_monitor_app'@'%'")
            media_rows = list(binding["media"].values())
            assert len(media_rows) == len({v["camera_id"] for v in media_rows}) == len(layouts) == 10
            assert {v["room_id"] for v in media_rows} == set(layouts)
            for entry in media_rows:
                c.execute("INSERT INTO camera(camera_id,room_id) VALUES(%s,%s)", (entry["camera_id"], entry["room_id"]))
        log("Migrations", module="monitor", applied=len(sql), scripts=[p.name for p in sql])
        db = MySQL(dict(host=host, port=portdb, database="campus_monitor", user="svc_monitor_app", password=pw), 24)
        if shared_test:
            auth = ThreadingHTTPServer((host, 0), TestKeys)
            threading.Thread(target=auth.serve_forever, daemon=True).start()
        base = "http://127.0.0.1:38381"
        producer, topics = start_brokers()
        from types import SimpleNamespace

        brokers = SimpleNamespace(
            bootstrap=KAFKA_BOOTSTRAP,
            redis_port=REDIS_PORT,
            redis_pass=REDIS_PASSWORD,
            producer=producer,
            close=lambda: producer.close(timeout=4),
        )
        log("Docker Redis/Kafka", redis_port=REDIS_PORT, kafka=KAFKA_BOOTSTRAP, topics=len(topics))
        a_proc = start_resource(tmp, portdb, admin, auth)
        seed_resource(admin)
        before = len(hits)
        cat = tmp / "catalog.json"
        policy = tmp / "query.json"
        media = {
            sid: dict(room_id=entry["room_id"], camera_id=entry["camera_id"], input_kind="VIDEO", source="REPLAY")
            for sid, entry in binding["media"].items()
        }
        for sid, item in list(media.items()):
            media["seq_" + sid] = dict(item, source="SIMULATED", input_kind="SEQUENCE")
        cat.write_text(json.dumps(dict(users={"test-admin": dict(authVersion=1, mediaRefs=list(media))}, media=media)), encoding="utf8")
        clients = {
            "d": dict(
                principal="SERVICE_D",
                latest={rid: "read" for rid in layouts},
                history=[dict(roomId=rid, scope="replay", start=tick.isoformat(), end=(tick + timedelta(days=1)).isoformat()) for rid in layouts],
            )
        }
        clients["student-query-service"] = clients["d"]
        clients["recommendation-service"] = dict(principal="SERVICE_C", latest={rid: "read" for rid in layouts})
        policy.write_text(json.dumps(dict(slots={"S3": ["00:00", "23:59:59"]}, clients=clients)), encoding="utf8")
        env = {k: v for k, v in os.environ.items() if not k.startswith("B_") and not k.lower().endswith("_proxy")}
        if shared_test:
            cfg = dict(
                APP_ENV="TEST",
                AUTH_JWKS_URI=f"http://127.0.0.1:{auth.server_port}/api/v1/auth/jwks",
                AUTH_ISSUER="b-local-smoke",
                AUTH_AUDIENCE="b-api-local",
                B_SERVICE_AUDIENCE="b-svc-local",
                B_RESOURCE_URL=base,
                MONITOR_SERVICE_TOKEN=resource_ticket,
                B_CATALOG=str(cat),
                B_QUERY_POLICY=str(policy),
                MYSQL_HOST=host,
                MYSQL_PORT=str(portdb),
                MONITOR_DB_NAME="campus_monitor",
                MONITOR_DB_USER="svc_monitor_app",
                MONITOR_DB_PASSWORD=pw,
                B_IDEMPOTENCY_HOURS="24",
            )
            env.pop("RESOURCE_BASE_URL", None)
            from monitor.config import runtime_env

            assert runtime_env(cfg)["B_RESOURCE_URL"] == "http://127.0.0.1:38381"
            if "--subms" in sys.argv:
                cfg["B_ENV"] = " test "
            assert runtime_env(cfg)["B_RESOURCE_URL"] == base
            log("A address check", test_port=38381, A_service=base)
        env.update(cfg, NO_PROXY="127.0.0.1,localhost", PYTHONDONTWRITEBYTECODE="1")
        argv = [sys.executable, "-B", "-m", "uvicorn", "monitor.main:build", "--factory", "--host", host, "--port", "38382", "--no-access-log"]
        boot_log = open(here / "B-boot.log", "ab")
        app = sp.Popen(argv, cwd=svc, env=env, stdout=boot_log, stderr=sp.STDOUT, creationflags=flags)
        for _ in range(80):
            assert app.poll() is None, "uvicorn failed"
            try:
                with socket.create_connection((host, 38382), 0.18):
                    break
            except OSError:
                time.sleep(0.12)
        else:
            raise RuntimeError("port 38382 not ready")
        log("Listening", endpoint="127.0.0.1:38382", factory="monitor.main:build", env_names=sorted(cfg))
        with httpx.Client(base_url="http://127.0.0.1:38382", trust_env=False, timeout=6) as client:
            result = client.get("/health")
            assert result.status_code == 200 and result.json()["code"] == 0, result.status_code
            log("B health", HTTP=200)
            import importlib

            st = SimpleNamespace(
                ten=True,
                host=host,
                base=base,
                here=here,
                day=day,
                tick=tick,
                portdb=portdb,
                db=db,
                tmp=tmp,
                admin=admin,
                repo=repo,
                log=log,
                run=run,
                catalog=cat,
                media=media,
                layouts=layouts,
                binding=binding,
                ticket=ticket,
                resource_ticket=resource_ticket,
                brokers=brokers,
                admin_connect=lambda: pymysql.connect(
                    host=host,
                    user=MYSQL_ADMIN_USER,
                    port=portdb,
                    password=MYSQL_ADMIN_PASSWORD,
                    autocommit=True,
                    charset="utf8mb4",
                    client_flag=CLIENT.MULTI_STATEMENTS,
                ),
                jwks=auth.server_port,
                uid=uid,
                key=key,
                kid=kid,
                lock=threading.Lock(),
                latest={},
                done=threading.Event(),
                started=now(),
            )

            def report_err(k, exc):
                where = [Path(f.filename).name + "@" + str(f.lineno) for f in traceback.extract_tb(exc.__traceback__)][-6:]
                log("ERROR", unit=k, kind=type(exc).__name__, where=where, code=getattr(exc, "code", None) if isinstance(getattr(exc, "code", None), int) else None)

            st.error = report_err
            (here / "active.json").write_text(json.dumps({"run": run, "date": day.isoformat(), "pid": os.getpid()}), encoding="utf8")
            active = {}
            tried = set()
            try:
                while not (here / "STOP.txt").exists() and app.poll() is None and a_proc.poll() is None:
                    for k in ["units", "engine", "web"]:
                        trigger = here / ("restart10-" + k + ".signal")
                        if not (here / (k + ".py")).exists() or (k in tried and not trigger.is_file()):
                            continue
                        if k == "engine" and "units" not in active:
                            continue
                        if k == "web" and "units" not in active:
                            continue
                        if trigger.is_file():
                            trigger.unlink()
                        tried.add(k)
                        try:
                            if k in active:
                                active.pop(k).close()
                            mod = importlib.reload(sys.modules[k]) if k in sys.modules else importlib.import_module(k)
                            item = mod.Component(st)
                            active[k] = item
                            item.start()
                            log("Started", unit=k)
                        except Exception as exc:
                            report_err(k, exc)
                            if k in active:
                                active.pop(k).close()
                    time.sleep(0.7)
            finally:
                st.done.set()
                for unit in reversed(list(active.values())):
                    try:
                        unit.close()
                    except Exception:
                        pass
        assert app.poll() is None
    finally:
        if producer:
            try:
                producer.close(timeout=4)
            except Exception:
                pass
        stop(app)
        stop(a_proc)
        if auth:
            auth.shutdown()
            auth.server_close()
        if admin:
            try:
                admin.close()
            except Exception:
                pass
        log("Stopped local processes", A=a_proc is None or a_proc.poll() is not None, uvicorn=app is None or app.poll() is not None)
if __name__=='__main__':
 try:
  state=here/'.state';state.mkdir(exist_ok=True)
  tmp=state/('run-'+run);tmp.mkdir(parents=True,exist_ok=True)
  run_local(tmp)
  log('PASS',scope=os.getenv('VERIFY_MODE','smoke'),id=run)
 except Exception as exc:
  err=traceback.extract_tb(exc.__traceback__)[-1]
  sections=[Path(f.filename).name+':'+str(f.lineno) for f in traceback.extract_tb(exc.__traceback__) if Path(f.filename).name in ('stack.py','infra.py','units.py')]
  log('FAIL',kind=type(exc).__name__,location=sections,reason=str(exc)[:110] if type(exc) in (AssertionError,KeyError,ValueError) else str(getattr(exc,'errno','') or ''),db_code=exc.args[0] if isinstance(exc,pymysql.MySQLError) and isinstance(exc.args[0],int) else None)
  sys.exit(1)