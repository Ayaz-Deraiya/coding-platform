import assert from 'node:assert/strict';
import test from 'node:test';
import { CameraObservations, TabAbsence, nextScheduledPhoto } from '../src/monitoringState.ts';
import { defaultProctoring } from '../src/proctoringPolicy.ts';

const policy={...defaultProctoring,camera:true,facePresence:true,baseline:true};
const start=Date.now();
const sample=(faces,quality=.9,distance)=>({available:true,analyzed:true,faces,quality,distance});

test('permission denial or camera interruption is unavailable observation, not face absence',()=>{
  const engine=new CameraObservations();
  for(let i=0;i<8;i++)engine.observe(start+i*2000,2000,{available:false,analyzed:false,faces:0,quality:0},policy);
  assert.equal(engine.metrics.unmonitoredMs,16000);
  assert.equal(engine.metrics.faceAbsenceCount,0);
  assert.equal(engine.score(policy),null);
});

test('poor lighting and isolated detection failures do not flag face absence',()=>{
  const engine=new CameraObservations();
  for(let i=0;i<8;i++)engine.observe(start+i*2000,2000,sample(0,.1),policy);
  assert.equal(engine.metrics.faceAbsenceCount,0);
  engine.observe(start+18000,2000,sample(0),policy);
  engine.observe(start+20000,2000,sample(1),policy);
  assert.equal(engine.metrics.faceAbsenceCount,0);
});

test('sustained absence and multiple faces are counted once per continuous observation',()=>{
  const engine=new CameraObservations();
  for(let i=0;i<10;i++)engine.observe(start+i*2000,2000,sample(0),policy);
  assert.equal(engine.metrics.faceAbsenceCount,1);
  assert.equal(engine.observe(start+20000,2000,sample(1),policy).events[0].type,'FACE_ABSENCE');
  for(let i=0;i<10;i++)engine.observe(start+22000+i*2000,2000,sample(2),policy);
  assert.equal(engine.metrics.multipleFaceCount,1);
  assert.equal(engine.observe(start+42000,2000,sample(1),policy).events[0].type,'MULTIPLE_FACES');
});

test('continuity mismatch needs consecutive observations; cooldown limits evidence capture',()=>{
  const engine=new CameraObservations();
  assert.equal(engine.observe(start,2000,sample(1,.9,.8),policy).events.length,0);
  engine.observe(start+2000,2000,sample(1,.9,.2),policy);
  assert.equal(engine.metrics.mismatchCount,0);
  const observed=[];
  for(let i=0;i<8;i++)observed.push(...engine.observe(start+4000+i*2000,2000,sample(1,.9,.8),policy).events);
  assert.equal(observed.length,1);assert.equal(observed[0].capture,true);
  engine.observe(start+20000,2000,sample(1,.9,.2),policy);
  const repeated=[];
  for(let i=0;i<8;i++)repeated.push(...engine.observe(start+22000+i*2000,2000,sample(1,.9,.8),policy).events);
  assert.equal(repeated.length,1);assert.equal(repeated[0].capture,false);
});

test('camera score is weighted observation quality and unavailable with insufficient observations',()=>{
  const engine=new CameraObservations();
  for(let i=0;i<4;i++)engine.observe(start+i*2000,2000,sample(1),policy);
  assert.equal(engine.score(policy),null);
  engine.observe(start+8000,2000,sample(1),policy);
  assert.equal(engine.score(policy),100);
  engine.observe(start+10000,2000,{available:false,analyzed:false,faces:0,quality:0},policy);
  assert.equal(engine.score(policy),83);
});

test('one continuous tab absence yields one duration',()=>{
  const tab=new TabAbsence();assert.equal(tab.hide(start),true);assert.equal(tab.hide(start+500),false);
  assert.deepEqual(tab.show(start+1000),{startedAt:start,endedAt:start+1000});assert.equal(tab.show(start+2000),null);
});

test('all ten photograph intervals are exact and missed timers do not cause a burst',()=>{
  for(let seconds=30;seconds<=300;seconds+=30){
    const interval=seconds*1000;
    assert.equal(nextScheduledPhoto(start,start,seconds),start+interval);
    assert.equal(nextScheduledPhoto(start,start+interval,seconds),start+2*interval);
    assert.equal(nextScheduledPhoto(start,start+interval*3+500,seconds),start+4*interval);
  }
});
