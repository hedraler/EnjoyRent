"""Loopback-only SMTP receiver. No message content or addresses are persisted."""
import lab
import re,secrets,sys,time,queue
from email.parser import BytesParser
from email.policy import default
from threading import Lock
from http.server import HTTPServer,BaseHTTPRequestHandler
from aiosmtpd.controller import Controller

class Mailbox:
    def __init__(self):
        self.latest={}
        self.lock=Lock()
    async def handle_RCPT(self,server,session,envelope,address,rcpt_options):
        if not address.endswith('@example.invalid') or address.startswith('undeliverable-'):
            return '550 rejected test recipient'
        envelope.rcpt_tos.append(address)
        return '250 OK'
    async def handle_DATA(self,server,session,envelope):
        message=BytesParser(policy=default).parsebytes(envelope.content)
        text=message.get_body(preferencelist=('plain',)).get_content()
        codes=re.findall(r'(?<![0-9])[0-9]{6}(?![0-9])',text)
        if len(codes)!=1 or len(envelope.rcpt_tos)!=1:return '550 bad test mail'
        with self.lock:
            self.purge()
            self.latest[envelope.rcpt_tos[0]]=(codes[0],time.monotonic()+300)
        return '250 delivered'
    def purge(self):
        self.latest={k:v for k,v in self.latest.items() if v[1]>time.monotonic()}
    def take(self,address):
        with self.lock:
            self.purge()
            return self.latest.pop(address,('',0))[0]

def port(env):return {'dev':24120,'test':24220,'exercise':24320,'bench':24420}[env]
def take(env,address):
    import requests
    sess=requests.Session()
    sess.trust_env=False
    r=sess.post('http://127.0.0.1:'+str(port(env)+1)+'/take',
        headers={'Authorization':'Bearer '+lab.config()['MAIL_PASSWORD']},data=address,timeout=4)
    if r.status_code!=200 or not re.fullmatch(r'\d{6}',r.text): raise RuntimeError('Mail not received')
    return r.text
def serve(env):
    box=Mailbox()
    token='Bearer '+lab.config()['MAIL_PASSWORD']
    class Receive(BaseHTTPRequestHandler):
        def log_message(self,*args):pass
        def do_POST(self):
            if not secrets.compare_digest(self.headers.get('Authorization',''),token) or self.path!='/take':
                self.send_error(403)
                return
            size=int(self.headers.get('Content-Length','0'))
            if size<1 or size>254:self.send_error(400);return
            value=box.take(self.rfile.read(size).decode('ascii'))
            self.send_response(200 if value else 404)
            self.send_header('Cache-Control','no-store')
            self.end_headers()
            self.wfile.write(value.encode('ascii'))
    mail=Controller(box,hostname='127.0.0.1',port=port(env),data_size_limit=65536)
    mail.start()
    with HTTPServer(('127.0.0.1',port(env)+1),Receive) as server:
        server.timeout=3
        while True:
            server.handle_request()
            with box.lock:box.purge()
if __name__=='__main__':serve(sys.argv[1])
