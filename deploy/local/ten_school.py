"""Local resource admin. Only compare the fixed roster with today's read-only school export."""
import json
import shutil
import subprocess as sp
import sys
import threading
import time
from pathlib import Path
from datetime import datetime, timezone, timedelta
from urllib.parse import parse_qs

PAIRS = ('1-2','3-4','5-6','7-8','9-10')
CAMPUS = timezone(timedelta(hours=8))

def connected(folder):
    try:
        info = json.loads((folder/'presence.json').read_bytes())
        return info['state']=='academic' and abs(time.time()*1000 - info['clock']) < 12000
    except (OSError,KeyError,ValueError,TypeError):
        return False

class RoomCollection:
    def __init__(self, s, bridge=None):
        self.directory = Path(__file__).resolve().parent/'school'
        self.bridge = bridge
        self.media = s.binding['media']
        self.rooms = {item['room_id'] for item in self.media.values()}
        if len(self.rooms)!=10 or len(self.media)!=10 or self.rooms!=set(s.layouts):
            raise ValueError('Inconsistent classroom roster')
        self.lock = threading.Lock()
        self.last = -100.0
        self.state = 'idle'
        self.target = ''

    def read(self, pair='', day=''):
        # Persist only filtered results. Never use an old slot as a current result.
        for name in ['availability.json'] + ([f'availability-{pair}.json'] if pair in PAIRS else []):
            try:
                doc = json.loads((self.directory/name).read_bytes())
                if pair and doc['pair']!=pair or day and doc['date']!=day: continue
                if set(doc['rooms'])!=self.rooms or doc['pair'] not in PAIRS:continue
                if any(type(r.get('listed')) is not bool or r.get('academic') is not None and type(r['academic']) is not int for r in doc['rooms'].values()):continue
                return doc
            except (OSError, ValueError, KeyError, AttributeError, TypeError):
                pass
        return {}

    def snapshot(self, pair='', day=''):
        data = self.read(pair,day)
        lookup = data.get('rooms',{})
        rows = []
        for clip, media in sorted(self.media.items()):
            room = media['room_id']
            item = lookup.get(room,{})
            rows.append(dict(room=room,clip=clip,capacity=len(media['positions']),
                             mapped=sum(bool(x) for x in media['positions'].values()),
                             listed=item.get('listed'),academic=item.get('academic')))
        with self.lock:
            return dict(date=data.get('date'),week=data.get('week'),captured=data.get('captured'),
                        pair=data.get('pair'),rooms=rows,state=self.state,target=self.target)

    def run(self, pair):
        succeeded = False
        try:
            folder = self.directory
            bridge = self.bridge if self.bridge and connected(self.bridge) else folder
            args = [sys.executable,'-E','-s','-B','-X','utf8','-u']
            if connected(bridge):
                args.extend(['refresh.py','--bridge',str(bridge),'--pair',pair])
            else:
                args.append('login.py')
            proc = sp.run(args, cwd=folder, input=(pair+'\n').encode(), stdout=sp.DEVNULL,
                          stderr=sp.DEVNULL, creationflags=sp.CREATE_NO_WINDOW, timeout=1050)
            succeeded = proc.returncode==0 and bool(self.read(pair,datetime.now(CAMPUS).date().isoformat()))
        except (OSError,sp.SubprocessError):
            pass
        finally:
            with self.lock:
                self.state = 'complete' if succeeded else 'failed'

    def handle(self, handler, role, parsed):
        if role != 'RESOURCE_ADMIN':return handler.fail()
        if handler.command=='GET':
            query = parse_qs(parsed.query)
            pair = query.get('pair',[''])[0]
            day = query.get('date',[''])[0]
            if pair and pair not in PAIRS:return handler.fail(400,'无效节次')
            return handler.send(self.snapshot(pair,day))
        if handler.command!='POST': return handler.fail(405)
        headers = handler.headers
        if headers.get('Origin')!='http://'+headers.get('Host','') or headers.get('X-Collection')!='school-ten':
            return handler.fail()
        if headers.get_content_type()!='application/json' or headers.get('Transfer-Encoding'):
            return handler.fail(415,'只接收 JSON')
        try:
            size = int(headers.get('Content-Length',0))
            if not 0<size<=100:raise ValueError
            body = json.loads(handler.rfile.read(size))
            if type(body)!=dict or set(body)!={'pair'} or body['pair'] not in PAIRS:raise ValueError
            pair = body['pair']
        except (KeyError,ValueError,TypeError):
            return handler.fail(400,'请选择今天的节次')
        if not shutil.which('node.exe') and not (self.bridge and connected(self.bridge)):
            return handler.fail(409,'更新教务需要本机 Node.js 和浏览器。')
        with self.lock:
            if self.state=='running':return handler.fail(409,'已有一轮教务查询正在进行。')
            if time.monotonic()-self.last<30:return handler.fail(429,'请在上次查询开始 30 秒后重试。')
            self.last = time.monotonic()
            self.state, self.target = 'running',pair
            threading.Thread(target=self.run,args=(pair,),daemon=True).start()
        return handler.send(dict(state='running',target=pair),202)
