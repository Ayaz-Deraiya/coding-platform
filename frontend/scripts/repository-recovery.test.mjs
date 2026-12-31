import assert from 'node:assert/strict';
import test from 'node:test';
import { recoverRepositoryDraft } from '../src/repositoryRecovery.ts';

test('offline edits recover against the unchanged workspace version',()=>{
  assert.deepEqual(recoverRepositoryDraft({version:3,files:{'main.py':'original'}},{version:3,files:{'main.py':'edited'}}),{files:{'main.py':'edited'},conflict:false});
});

test('a committed save with a lost response does not remain dirty',()=>{
  assert.deepEqual(recoverRepositoryDraft({version:4,files:{'main.py':'edited'}},{version:3,files:{'main.py':'edited'}}),{files:{},conflict:false});
});

test('a newer remote revision preserves unresolved local code for review',()=>{
  assert.deepEqual(recoverRepositoryDraft({version:4,files:{'main.py':'remote','helper.py':'same'}},{version:3,files:{'main.py':'local','helper.py':'same'}}),{files:{'main.py':'local'},conflict:true});
});
