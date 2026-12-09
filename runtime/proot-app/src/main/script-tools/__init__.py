import json, os, socket, time, uuid
def call(tool, args=None):
    reply = _exchange(dict(id=uuid.uuid4().hex,tool=tool,args={} if args is None else args))
    receipt = reply.pop('receipt', None)
    if receipt: _exchange(dict(received=receipt))
    return reply
def _exchange(frame):
    if not os.environ.get('HELIX_TOOLS_SOCKET'): raise RuntimeError('BRIDGE_DISABLED')
    body = json.dumps(dict(proof=os.environ['HELIX_TOOLS_PROOF'], **frame), separators=(',',':')).encode() + b'\n'
    if len(body) > 262144: raise ValueError('BRIDGE_REQUEST_TOO_LARGE')
    remaining = float(os.environ['HELIX_TOOLS_DEADLINE']) / 1000 - time.time()
    if remaining <= 0: raise RuntimeError('BRIDGE_EXPIRED')
    try:
        with socket.socket(socket.AF_UNIX) as channel:
            channel.settimeout(remaining)
            channel.connect('\0' + os.environ['HELIX_TOOLS_SOCKET'])
            channel.sendall(body)
            output = bytearray()
            while len(output) <= 262144:
                chunk = channel.recv(min(65536, 262145 - len(output)))
                if not chunk: raise RuntimeError('BRIDGE_RESULT_UNKNOWN_DO_NOT_REPLAY')
                output.extend(chunk)
                if output.endswith(b'\n'): return json.loads(output)
            raise RuntimeError('BRIDGE_RESULT_TOO_LARGE_DO_NOT_REPLAY')
    except OSError:
        raise RuntimeError('BRIDGE_TRANSPORT_UNKNOWN_DO_NOT_REPLAY') from None
