import time, traceback, httpx
import verify_cloud
def run():
    with httpx.Client(base_url='http://127.0.0.1:5396',trust_env=False,timeout=15) as http:
        s=http.get('/local/status').json()
        print('Data source',s['visionMode'],'ready',s['ready'],'active',s['active'],'archive',s['frames'])
        assert s['classroom']=='KZ-TEN' and s['ready']
        school=http.get('/local/school',headers={'X-Demo-Role':'RESOURCE_ADMIN'}).json()
        assert len(school['rooms'])==len(set(r['room'] for r in school['rooms']))==10
        assert http.get('/local/school').status_code==403
        for i in range(10):
            try:
                v=verify_cloud.check()
                if v:break
            except (httpx.HTTPError,AssertionError):
                if i==9:raise
            time.sleep(4)
        else:raise RuntimeError('Waiting for ten current observations')
        print('Verified A/B/C/D and E endpoint',len(v['rooms']),'rooms',sum(t['seats'] for t in v['rooms'].values()),'seats')
        points=http.get('/local/archive').json()
        if len(points)!=200:raise RuntimeError('History is still being prepared')
        for row in school['rooms']:
            k=row['room']
            assert v['rooms'][k]['seats']==row['capacity'] and v['rooms'][k]['clip']==row['clip']
            history=[p for p in points if p['room']==k]
            assert {p['media']//30000 for p in history}==set(range(20))
            for p in (history[0],history[-1]):
                reply=http.get('/api/v1/monitor/rooms/'+k+'/states/history',params={'at':p['at']},headers={'X-Demo-Role':'MONITOR_ADMIN'})
                frame=reply.json()['data']['items'][0]
                assert frame['source']=='REPLAY' and len(frame['seats'])==row['capacity']
        print('History: 10 x 20 samples, 20 boundary frames read via IF-B-03')
        print('PASS',s['visionMode'])
if __name__=='__main__':
    try:run()
    except Exception as e:
        print('NOT VERIFIED',type(e).__name__,[(t.name,t.lineno) for t in traceback.extract_tb(e.__traceback__)[-3:]])
        raise SystemExit(1)
