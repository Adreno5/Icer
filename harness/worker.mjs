import {isMainThread,parentPort,workerData,Worker} from 'node:worker_threads';
import {runCourse} from './measure.mjs';
import {replayCourse} from './replay.mjs';
if(!isMainThread && parentPort && workerData?.job==='icer-bench'){
  try {parentPort.postMessage({result:workerData.record?replayCourse(workerData):runCourse(workerData)});}
  catch(e){parentPort.postMessage({error:e.message,stack:e.stack});}
}
// A stuck synchronous step cannot starve the independent parent's watchdog.
export function runIsolated(data,timeout){
  return new Promise((resolve,reject)=>{
    const worker=new Worker(new URL(import.meta.url),{workerData:{...data,job:'icer-bench'},execArgv:[]});
    const timer=setTimeout(()=>{void worker.terminate();reject(Error(`wall timeout (${timeout} ms)`));},timeout);
    worker.once('message',m=>{clearTimeout(timer);void worker.terminate();if(m.error)reject(Error(m.error));else resolve(m.result);});
    worker.once('error',e=>{clearTimeout(timer);reject(e);});
    worker.once('exit',code=>{clearTimeout(timer);reject(Error(`worker exited without result (${code})`));});
  });
}
