// Optional recovery only: the benchmark itself neither calls Git nor needs .git.
import fs from 'node:fs';
import path from 'node:path';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
import {root} from './cases.mjs';
import {originalPath,readJson,dir} from './report.mjs';
const blobId='27fcd32:index.html', lfHash='5b546081da56b6a6aa89cce3c2865ca5334f268af4fd1d2242a18193d88e44a0';
const {htmlSha256,snapshot}=readJson(originalPath);
const digest=b=>createHash('sha256').update(b).digest('hex');
try {
  const git=(...args)=>execFileSync('git',args,{cwd:root,encoding:'buffer',windowsHide:true});
  const raw=git('cat-file','blob',blobId);assert.equal(digest(raw),lfHash,'unexpected Git blob');
  let bytes=git('cat-file','--filters','--path=index.html',blobId);
  if(digest(bytes)!==htmlSha256){
    // Other checkouts can use LF. Convert only the verified LF blob. latin1 is
    // byte-preserving for each of the 256 byte values; no UTF transcoding.
    bytes=Buffer.from(raw.toString('latin1').replaceAll('\n','\r\n'),'latin1');
  }
  assert.equal(digest(bytes),htmlSha256,'restored bytes differ from the original snapshot');
  const out=path.join(dir,snapshot);fs.mkdirSync(path.dirname(out),{recursive:true});
  if(fs.existsSync(out))assert.equal(digest(fs.readFileSync(out)),htmlSha256,'existing snapshot differs; refusing overwrite');
  else fs.writeFileSync(out,bytes,{flag:'wx'});
  console.log(`${digest(fs.readFileSync(out))}  ${out}`);
}catch(e){console.error(e.message);process.exitCode=1;}
