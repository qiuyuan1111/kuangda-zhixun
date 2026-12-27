"""Loopback classroom gateway. No production users or video upload."""
import json,mimetypes,threading,time,httpx,re
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import urlsplit,unquote
from datetime import datetime,UTC,timedelta
from settings import MODE,LIVE,COMPUTE
from vision_link import cloud,version
from academic_roster import AcademicCollection as RoomCollection
class Component:
 def __init__(self,s):
  self.s=s
  self.server=None
  self.http=httpx.Client(trust_env=False,timeout=httpx.Timeout(20,connect=2),limits=httpx.Limits(max_keepalive_connections=14,max_connections=45))
 def start(self):
  s=self.s
  http=self.http
  catalog=s.repo/'frontend/dist'
  if not isinstance(getattr(s,'room_collection',None),RoomCollection):s.room_collection=RoomCollection(s)
  backends=dict(resource=38381,monitor=38382,search=38383,seatmap=38384,governance=38385)
  port=5396
  clips={a['room_id']:k for k,a in s.binding['media'].items()}
  vids={v['room_id']:v['camera_id'] for v in s.binding['media'].values()}
  preview=s.here/(s.run+'.ecs-history.json')
  rooms={r:{'clip':clips.get(r,''),'capacity':len(v['seats']),'camera':vids.get(r,''),'grid':[[p['row'],p['col']] for p in sorted(v['seats'],key=lambda x:x['posId'])]} for r,v in sorted(s.layouts.items())}
  def archive():
   if not preview.exists():return []
   data=json.loads(preview.read_bytes())
   return sorted([dict(ref=ref,preview=it['preview'],compute='ECS',at=it['frame']['captureTime'],room=val['room'],media=it['media'],n=i,session=it['frame']['sessionId']) for ref,val in data.items() if val.get('release')==version for i,it in enumerate(val['frames'])],key=lambda x:x['at'])
  def setup():
   index=archive()
   first=datetime.fromisoformat(index[0]['at']) if index else s.started
   dt=(min(first,s.started)-timedelta(seconds=1)).astimezone(UTC).isoformat(timespec='seconds')
   end=(datetime.now(UTC)+timedelta(seconds=1)).isoformat(timespec='seconds')
   return dict(pictures=False,visionMode=MODE,rooms=rooms,start=dt,end=end,archive=index,active=list(vids),slot='S3',businessDate=s.day.isoformat())
  def details():
   with s.lock:
    latest={k:dict(captureTime=v['at'],clip=v['ref'],mediaMs=v['media'],inferenceMs=v['elapsed'],batch=v['batch'],sample=v['n']) for k,v in s.latest.items() if v.get('compute')==COMPUTE}
   connected=(cloud.status=='connected' and (not LIVE or (cloud.proc is not None and cloud.proc.poll() is None)) and time.time()-cloud.last_ok<=65)
   state='connected' if connected else ('connecting' if cloud.status=='connecting' else 'offline')
   return dict(scope=getattr(s,"room_scope",None),roomCount=len(rooms),run=s.run,ready=s.units_ready,active=len(latest) if connected else 0,frames=len(archive()),date=s.day.isoformat(),classroom='KZ-TEN',
               visionMode=MODE,vision=state,compute=COMPUTE if latest and connected else None,localFallback=False,
               release=version,clips=(cloud.handshake or {}).get('clips',0),latest=latest,lastInference=cloud.last_infer)
  class Handler(BaseHTTPRequestHandler):
   def log_message(self,*a):pass
   def headers_for(self,status,ctype,n=None):
    self.send_response(status)
    self.send_header('Content-Type',ctype)
    self.send_header('Cache-Control','no-store')
    self.send_header('Referrer-Policy','no-referrer')
    self.send_header('X-Content-Type-Options','nosniff')
    self.send_header('X-Frame-Options','DENY')
    self.send_header('Cross-Origin-Resource-Policy','same-origin')
    self.send_header('Content-Security-Policy',"default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; object-src 'none'; frame-ancestors 'none'; base-uri 'none'")
    if n is not None:self.send_header('Content-Length',str(n))
   def send(self,body,status=200,ctype='application/json; charset=utf-8'):
    raw=body if type(body)==bytes else json.dumps(body,ensure_ascii=False).encode()
    self.headers_for(status,ctype,len(raw));self.end_headers()
    self.wfile.write(raw)
   def fail(self,status=403,msg='当前身份无权访问'):
    self.send(dict(code=status*100+1,message=msg,traceId=s.uid(),data=None),status)
   def do_GET(self):
    host=self.headers.get('Host','')
    if host not in (f'127.0.0.1:{port}',f'localhost:{port}') or self.headers.get('Sec-Fetch-Site','none') not in ('same-origin','none') or self.headers.get('Origin','http://'+host)!='http://'+host:return self.fail()
    parsed=urlsplit(self.path)
    path=parsed.path
    if parsed.netloc or parsed.scheme or '..' in unquote(path) or '\\' in unquote(path):return self.fail(400,'无效路径')
    role=self.headers.get('X-Demo-Role','STUDENT')
    try:
     if path.startswith('/api/v1/'):return self.proxy(path,role)
     if path=='/local/school':return s.room_collection.handle(self,role,parsed)
     if self.command!='GET':return self.fail(405)
     if path=='/local/status':
      return self.send(details())
     if path=='/local/archive':return self.send(archive())
     if path=='/local/still':return self.fail(403,'队友模式只提供座位结果')
     if path.startswith('/assets/') or path.endswith(('.svg','.ico')):
      f=(catalog/path.lstrip('/')).resolve()
      if not f.is_relative_to(catalog) or not f.is_file():return self.fail(404,'未找到文件')
      ctype={'.css':'text/css','.js':'text/javascript','.svg':'image/svg+xml'}.get(f.suffix) or mimetypes.guess_type(f.name)[0] or 'application/octet-stream'
      return self.send(f.read_bytes(),200,ctype)
     src=(catalog/'index.html').read_text(encoding='utf8')
     data=json.dumps(setup(),ensure_ascii=False).replace('<','\\u003c')
     return self.send(src.replace('</head>','<script id="classroom" type="application/json">'+data+'</script></head>').encode(),200,'text/html; charset=utf-8')
    except (ConnectionError, BrokenPipeError):return
    except Exception as exc:
     s.error('web',exc)
     try:self.fail(503,'本地服务暂未就绪，请稍后刷新')
     except Exception:pass
   do_PATCH=do_GET
   do_POST=do_GET
   do_PUT=do_GET
   def proxy(self,path,role):
    module=path.split('/')[3]
    if module not in backends or role not in s.tokens:return self.fail()
    if module=='resource' and role!='RESOURCE_ADMIN':return self.fail()
    if module=='monitor' and (role!='MONITOR_ADMIN' or self.command!='GET' or not re.fullmatch(r'/api/v1/monitor/rooms/[\w-]+/states/(latest|history)',path)):return self.fail()
    if module=='search' and role!='STUDENT':return self.fail()
    if module=='seatmap' and role not in ['STUDENT','MONITOR_ADMIN','GOVERNANCE_ADMIN']:return self.fail()
    if module=='governance' and role not in ['STUDENT','GOVERNANCE_ADMIN']:return self.fail()
    n=int(self.headers.get('Content-Length',0))
    if self.headers.get('Transfer-Encoding') or n<0 or n>2000000:return self.fail(400,'请求体超出范围')
    headers={k:self.headers[k] for k in ('Accept','Content-Type','X-Trace-Id','Idempotency-Key','X-Page-Id','If-Match','Last-Event-ID') if self.headers.get(k)}
    headers['Authorization']='Bearer '+(s.services['D'] if module=='monitor' else s.tokens[role])
    headers['Accept-Encoding']='identity'
    url='http://127.0.0.1:'+str(backends[module])+self.path
    isstream=path.endswith('/stream')
    with http.stream(self.command,url,headers=headers,content=self.rfile.read(n) if n else None,timeout=httpx.Timeout(80 if isstream else 16,connect=3)) as r:
     stream=isstream and r.status_code==200 and 'text/event-stream' in r.headers.get('Content-Type','')
     data=b'' if stream else r.read()
     if module=='monitor' and path.endswith('/latest') and r.status_code==200:
      # Hide older snapshots from the previous local inference session, including during initial SSH setup.
      frame=json.loads(data).get('data') or {}
      with s.lock:origin=s.origins.get((path.split('/')[5],frame.get('captureTime'))) if hasattr(s,'origins') else None
      if not origin or origin.get('compute')!=COMPUTE:return self.fail(503,'等待下一轮采样')
     self.headers_for(r.status_code,r.headers.get('Content-Type','application/json'),None if stream else len(data))
     for name in ('x-trace-id','x-page-id','etag','retry-after','x-page-expires-at','x-layout-version'):
      if name in r.headers:self.send_header(name,r.headers[name])
     self.end_headers()
     if stream:
      try:
       for chunk in r.iter_bytes():
        self.wfile.write(chunk)
        self.wfile.flush()
      except (httpx.HTTPError,ConnectionError):pass
     else:
      if r.status_code>=400:
       try:code=json.loads(data).get('code')
       except Exception:code=None
       s.log('HTTP response',module=module,method=self.command,status=r.status_code,code=code,trace=r.headers.get('x-trace-id','')[:36])
      self.wfile.write(data)
  self.server=ThreadingHTTPServer(('127.0.0.1',port),Handler)
  self.thread=threading.Thread(target=self.server.serve_forever,daemon=True)
  self.thread.start()
 def close(self):
  if self.server:
   self.server.shutdown()
   self.server.server_close()
  self.http.close()