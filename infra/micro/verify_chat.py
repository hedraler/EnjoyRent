"""WebSocket, Redis, RocketMQ and MySQL. Uses only generated text and isolated participants."""
import json,uuid,time,sys,contextlib
import lab,runner
from verify_identity import Client
sys.path.append(str(lab.AGENT/'.venv/Lib/site-packages'))
from websockets.sync.client import connect
from websockets.exceptions import ConnectionClosed

def verify(env):
    c=Client(env)
    call=c.request
    a=c.login()
    b=c.login('demo_creator')
    admin=c.login('demo_admin')
    at=a['accessToken']
    bt=b['accessToken']
    ids=[a['user']['id'],b['user']['id']]
    def open_socket():
        runner.check()
        return connect(runner.url(env,'web').replace('http://','ws://')+'/ws/conversations',
                       origin=runner.url(env,'web'),proxy=None,open_timeout=8,close_timeout=3)
    def read(ws,expected='',failure=0):
        until=time.monotonic()+16
        while time.monotonic()<until:
            item=json.loads(ws.recv(timeout=max(.1,until-time.monotonic())))
            assert item['code']==failure,('ws-code',item['code'],expected)
            if failure or item['data']['type']==expected:
                print('socket',expected or failure,flush=True)
                c.out.append(dict(case=expected or 'denied',code=item['code']))
                return item.get('data')
        raise TimeoutError('No '+expected)
    def send(ws,kind,**data):
        runner.check()
        ws.send(json.dumps(dict(type=kind,**data)))
    def auth(ws,token):
        send(ws,'AUTH',accessToken=token,workspace='PERSONAL')
        read(ws,'AUTHENTICATED')
    def closed(ws):
        try:
            while True: ws.recv(timeout=5)
        except ConnectionClosed as close:
            code=close.rcvd.code if close.rcvd else -1
            print('socket closed',code,flush=True)
            c.out.append(dict(case='closed',close=code))
            return code
    with open_socket() as ws:
        send(ws,'AUTH',accessToken='invalid')
        read(ws,failure=40101)
        assert closed(ws)==4001
    with open_socket() as ws:
        send(ws,'AUTH',accessToken=at,workspace='OWNER')
        read(ws,failure=40301)
        assert closed(ws)==4004
    rid=str(uuid.uuid4())
    link=call('contact','/api/conversations',200,at,dict(contextType='USER',contextId=ids[1])).json()['data']
    cid=link['id']
    url='/api/conversations/'+str(cid)+'/messages'
    call('notPeer',url,[403,404],admin['accessToken'])
    with open_socket() as sender,open_socket() as reader:
        auth(sender,at)
        auth(reader,bt)
        send(sender,'PING')
        read(sender,'PONG')
        post=dict(conversationId=cid,requestId=rid,body='测试消息 '+rid[-6:])
        send(sender,'SEND_MESSAGE',**post)
        ack=read(sender,'MESSAGE_ACK')
        mid=ack['message']['id']
        assert ack['requestId']==rid
        push=read(reader,'NEW_MESSAGE')
        assert push['message']['id']==mid
        send(sender,'SEND_MESSAGE',**post)
        assert read(sender,'MESSAGE_ACK')['message']['id']==mid
        call('sameRequest',url,200,at,dict(requestId=rid,body=post['body']))
        call('conflictingRequest',url,409,at,dict(requestId=rid,body='另一条内容'))
        call('markRead',f'/api/me/conversations/{cid}/read',200,bt,{'throughMessageId':mid})
        # 已读同步仅通知读者自己的连接，避免向对方公开本人阅读轨迹。
        read(reader,'CONVERSATION_READ')
        send(sender,'PING')
        assert json.loads(sender.recv(timeout=5))['data']['type']=='PONG'
        call('inbox','/api/me/unread-counts',200,bt)
        call('notices','/api/me/business-notices',200,bt)
        c.logout(a['refreshToken'])
        send(sender,'PING')
        reply=json.loads(sender.recv(timeout=6))
        while reply['code']==0:reply=json.loads(sender.recv(timeout=6))
        assert reply['code'] in (40101,40103)
        assert closed(sender) in (4001,4003)
    a=c.login()
    lost=str(uuid.uuid4())
    call('offlineMessage',url,200,a['accessToken'],dict(requestId=lost,body='重连补查'))
    with open_socket() as ws:
        auth(ws,bt)
        messages=call('reconnect',url,200,bt).json()['data']['items']
        assert messages[0]['body']=='重连补查' and messages[0]['id']>mid
    with lab.connect('ms_'+env+'_message',autocommit=True) as db,db.cursor() as cur:
        for i in range(60):
            cur.execute('SELECT COUNT(*) FROM notification WHERE user_id=%s AND source_message_id IN (%s,%s)',(ids[1],mid,messages[0]['id']))
            if cur.fetchone()[0]==2:break
            time.sleep(.25)
        else:raise RuntimeError('chat notices missing')
        cur.execute('SELECT count(*) FROM consultation_message WHERE sender_user_id=%s AND request_id=%s',(ids[0],rid))
        assert cur.fetchone()==(1,)
        cur.execute('SELECT read_at IS NOT NULL FROM notification WHERE user_id=%s AND source_message_id=%s',(ids[1],mid))
        assert cur.fetchone()==(1,)
        cur.execute("SELECT COUNT(*) FROM event_receipt WHERE source='message' AND event_id IN (%s,%s)",('chat:message:'+str(mid),'chat:message:'+str(messages[0]['id'])))
        assert cur.fetchone()==(2,)
    for user in (a,b,admin):c.logout(user['refreshToken'])
    c.out.append(dict(case='SQL dedup and MQ receipts',messages=2,receipts=2,firstRead=True))
    c.save('chat')

if __name__=='__main__':verify(sys.argv[1])
