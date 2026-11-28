// Read-only check: reference CSVs are data, never generated in place by a build or a test.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import solver from './guidance-fixtures.cjs';
import {courseRows} from './web-course-reference.mjs';
for(const [generate,csv] of [[solver.guidanceRows,'guidance-parity.csv'],[courseRows,'web-courses.csv']]) {
  const stored=fs.readFileSync(new URL('../src/test/resources/'+csv,import.meta.url),'utf8');
  const [sha,...a]=generate(), [saved,...b]=stored.trimEnd().split(/\r?\n/);
  // The SHA records the generating file. A cosmetic edit or CRLF checkout is not a mathematical change.
  assert.deepEqual(a,b,csv+': generated data differs');
  console.log(`${csv}: ${a.length-1} rows match; ${sha}${sha===saved?'':` (stored ${saved})`}`);
}
