#!/usr/bin/env python3
"""Real Codex + Android PRoot + local Responses SSE fixture (no real API key)."""
import http.server, json, pathlib, selectors, subprocess, threading, time, sys, uuid
try:
    from .runtime_probe import prepare, WORK
except ImportError:
    from runtime_probe import prepare, WORK

requests = []
TOOL = '--tool' in sys.argv
INTERRUPT = '--interrupt' in sys.argv
CALL_ID = 'call_' + uuid.uuid4().hex

class StreamBarrier:
    chunks = ('SACHET_', 'STREAM_', 'OK')
    def __init__(self):
        self.gates = [threading.Event() for _ in range(4)]
        self.gates[0].set()
        self.sent_at = []
        self.final_sent = threading.Event()
    def release(self, index): self.gates[index].set()
    def release_all(self):
        for gate in self.gates: gate.set()
    def wait(self, index):
        if not self.gates[index].wait(60): raise TimeoutError('stream observer did not release barrier')

class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        if INTERRUPT:
            time.sleep(3)
            self.close_connection = True
            return
        requests.append({'path': self.path, 'stream': body.get('stream'), 'model': body.get('model'), 'tools':[t.get('name',t.get('type')) for t in body.get('tools',[])]})
        if TOOL:
            requests[-1]['tool_outputs'] = [x.get('output') for x in body.get('input', []) if isinstance(x, dict) and x.get('type') == 'function_call_output']
        item = {'id':'msg_fixture','type':'message','role':'assistant','status':'completed','content':[{'type':'output_text','text':'SACHET_STREAM_OK','annotations':[]}]}
        if TOOL and not any(x.get('type') == 'function_call_output' for x in body.get('input', []) if isinstance(x, dict)):
            item = {'id':'fc_' + CALL_ID,'type':'function_call','call_id':CALL_ID,'name':'exec_command','arguments':json.dumps({'cmd':'printf SACHET_TOOL_OK > sachet-tool-probe.txt','max_output_tokens':100}), 'status':'completed'}
        response = {'id':'resp_fixture','object':'response','created_at':1,'status':'completed','model':body.get('model'),'output':[item], 'usage':{'input_tokens':10,'output_tokens':5,'total_tokens':15}}
        events = [
            ('response.created', {'response':{**response, 'status':'in_progress','output':[]}}),
            ('response.output_item.added', {'output_index':0,'item':{**item,'status':'in_progress','content':[]}}),
            ('response.content_part.added', {'item_id':item['id'],'output_index':0,'content_index':0,'part':{'type':'output_text','text':'','annotations':[]}}),
            *[('response.output_text.delta', {'item_id':item['id'],'output_index':0,'content_index':0,'delta':chunk}) for chunk in StreamBarrier.chunks],
            ('response.output_text.done', {'item_id':item['id'],'output_index':0,'content_index':0,'text':'SACHET_STREAM_OK'}),
            ('response.output_item.done', {'output_index':0,'item':item}),
            ('response.completed', {'response':response}),
        ]
        if item['type'] == 'function_call':
            events = [('response.created', {'response':{**response,'status':'in_progress','output':[]}}),
                      ('response.output_item.added', {'output_index':0,'item':item}),
                      ('response.output_item.done', {'output_index':0,'item':item}),
                      ('response.completed', {'response':response})]
        self.send_response(200); self.send_header('Content-Type','text/event-stream'); self.end_headers()
        barrier = getattr(self.server, 'stream_barrier', None)
        chunk_index = 0
        for seq, (kind, data) in enumerate(events):
            if barrier is not None and item['type'] == 'message':
                if kind == 'response.output_text.delta':
                    barrier.wait(chunk_index)
                    barrier.sent_at.append(time.monotonic_ns())
                    chunk_index += 1
                elif kind == 'response.output_text.done': barrier.wait(3)
                if kind == 'response.completed': barrier.final_sent.set()
            self.wfile.write(('event: '+kind+'\ndata: '+json.dumps({'type':kind,'sequence_number':seq,**data})+'\n\n').encode()); self.wfile.flush()
        self.close_connection = True

def main():
    args, env = prepare()
    marker = WORK/'workspace/sachet-tool-probe.txt'
    if TOOL: marker.unlink(missing_ok=True)
    server = http.server.ThreadingHTTPServer(('127.0.0.1',0),Fixture)
    barrier = StreamBarrier()
    if not TOOL and not INTERRUPT: server.stream_barrier = barrier
    threading.Thread(target=server.serve_forever,daemon=True).start()
    home = WORK / 'codex-home'
    (home/'config.toml').write_text(f'''model = "gpt-5.1-codex"
model_provider = "fixture"
approval_policy = "on-request"
sandbox_mode = "read-only"
[model_providers.fixture]
name = "Local test fixture"
base_url = "http://127.0.0.1:{server.server_port}"
env_key = "SACHET_FIXTURE_KEY"
wire_api = "responses"
requires_openai_auth = false
''')
    env['SACHET_FIXTURE_KEY'] = 'not-a-real-credential'
    proc = subprocess.Popen(args+['app-server'],env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=open(WORK/'stream-stderr.log','w'),text=True,bufsize=1)
    def send(id,method,params):
        obj={'method':method,'params':params}
        if id is not None: obj['id']=id
        proc.stdin.write(json.dumps(obj)+'\n'); proc.stdin.flush()
    sel=selectors.DefaultSelector(); sel.register(proc.stdout,selectors.EVENT_READ)
    seen=[]; buffer=b''
    def until(predicate):
        nonlocal buffer
        end=time.monotonic()+60
        while time.monotonic()<end:
            if b'\n' not in buffer:
                if not sel.select(1): continue
                import os
                chunk=os.read(proc.stdout.fileno(),65536)
                if not chunk: raise RuntimeError('app-server exited')
                buffer += chunk
            while b'\n' in buffer:
                line,buffer=buffer.split(b'\n',1); obj=json.loads(line); seen.append(obj)
                if predicate(obj): return obj
        raise TimeoutError('No expected event; methods='+str([o.get('method',o.get('id')) for o in seen]))
    try:
        send('1','initialize',{'clientInfo':{'name':'coding_sachet_test','version':'0.1.0'},'capabilities':{'experimentalApi':False}})
        assert 'result' in until(lambda o:o.get('id')=='1')
        send(None,'initialized',{})
        send('2','thread/start',{'cwd':'/workspace','model':'gpt-5.1-codex','sandbox':'workspace-write' if TOOL else 'read-only','approvalPolicy':'on-request'})
        thread=until(lambda o:o.get('id')=='2')['result']['thread']['id']
        send('3','turn/start',{'threadId':thread,'input':[{'type':'text','text':'Reply with SACHET_STREAM_OK. Do not use tools.','text_elements':[]}]})
        if INTERRUPT:
            started = until(lambda o:o.get('id')=='3')
            turn = started['result']['turn']['id']
            if not any(o.get('method') == 'turn/started' for o in seen):
                until(lambda o:o.get('method') == 'turn/started')
            send('interrupt','turn/interrupt',{'threadId':thread,'turnId':turn})
            result = until(lambda o:o.get('method')=='turn/completed')
            assert result['params']['turn']['status'] == 'interrupted', result
            print('PASS real turn/interrupt -> turn/completed status interrupted')
            return
        observed_at = []
        if not TOOL:
            received = ''
            for index, chunk in enumerate(barrier.chunks):
                event = until(lambda o:o.get('method') == 'item/agentMessage/delta')
                received += event['params']['delta']
                observed_at.append(time.monotonic_ns())
                assert received == ''.join(barrier.chunks[:index + 1]), received
                assert not barrier.final_sent.is_set(), 'provider final escaped observer barrier'
                assert not any(o.get('method') == 'turn/completed' for o in seen)
                print('INTERMEDIATE', index + 1, 'observed_ns', observed_at[-1], 'provider_final_blocked', flush=True)
                barrier.release(index + 1)
        result=until(lambda o:o.get('method')=='turn/completed')
        if TOOL:
            for obj in seen:
                if obj.get('method') in ('item/started','item/completed','error','turn/completed') or 'commandExecution' in obj.get('method',''):
                    print('TOOL_EVENT', json.dumps(obj)[:4000])
            print('TOOL_REQUESTS', json.dumps(requests))
            assert marker.exists() and marker.read_text() == 'SACHET_TOOL_OK', 'Sandboxed command did not write marker; inspect TOOL_EVENT'
            print('PASS real sandboxed Codex command wrote workspace marker')
        text=''.join(o.get('params',{}).get('delta','') for o in seen if o.get('method')=='item/agentMessage/delta')
        assert text=='SACHET_STREAM_OK', (text,result)
        assert result['params']['turn']['status']=='completed',result
        assert requests and requests[0]['path']=='/responses' and requests[0]['stream'] is True,requests
        send('4','thread/resume',{'threadId':thread,'cwd':'/workspace'})
        resumed=until(lambda o:o.get('id')=='4')
        assert resumed['result']['thread']['id']==thread,resumed
        print('PASS thread/resume retains thread identity')
        print('PASS Responses SSE through real Codex app-server + PRoot on Android')
        print('REQUEST',json.dumps(requests));print('DELTA',text);print('TURN',result['params']['turn']['status'])
        (WORK/'stream-result.json').write_text(json.dumps({'requests':requests,'delta':text,'status':result['params']['turn']['status'],
            'fixture_sent_ns':barrier.sent_at, 'rpc_observed_ns':observed_at},indent=2))
    finally:
        barrier.release_all()
        proc.terminate()
        try:proc.wait(5)
        except subprocess.TimeoutExpired:proc.kill();proc.wait()
        server.shutdown()
        server.server_close()

if __name__=='__main__': main()
