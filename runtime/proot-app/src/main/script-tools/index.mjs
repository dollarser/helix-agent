import net from 'node:net';
import {randomUUID} from 'node:crypto';
export async function call(tool,args={}) {
  const result=await exchange({id:randomUUID().replaceAll('-',''),tool,args});
  if(result.receipt){await exchange({received:result.receipt});delete result.receipt;}
  return result;
}
async function exchange(frame) {
  if(!process.env.HELIX_TOOLS_SOCKET) throw new Error('BRIDGE_DISABLED');
  const body=JSON.stringify({proof:process.env.HELIX_TOOLS_PROOF,...frame})+'\n';
  if(Buffer.byteLength(body)>262144) throw new Error('BRIDGE_REQUEST_TOO_LARGE');
  const remaining=Number(process.env.HELIX_TOOLS_DEADLINE)-Date.now();
  if(!(remaining>0)) throw new Error('BRIDGE_EXPIRED');
  return new Promise((resolve,reject)=>{
    const socket=net.createConnection({path:'\0'+process.env.HELIX_TOOLS_SOCKET});
    let chunks=[],size=0,done=false;
    const fail=()=>{if(!done){done=true;socket.destroy();
      reject(new Error('BRIDGE_RESULT_UNKNOWN_DO_NOT_REPLAY'));}};
    socket.setTimeout(remaining,fail);
    socket.on('connect',()=>socket.write(body));
    socket.on('error',fail);socket.on('end',fail);
    socket.on('data',chunk=>{
      size+=chunk.length;if(size>262144){fail();return;}chunks.push(chunk);
      if(chunk[chunk.length-1]===10){
        try{const result=JSON.parse(Buffer.concat(chunks).toString('utf8'));
          done=true;socket.destroy();resolve(result);}
        catch{fail();}
      }
    });
  });
}
