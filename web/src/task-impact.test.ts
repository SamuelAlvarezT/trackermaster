import { expect,it } from 'vitest';
import { impactQuadrant,readScore } from './task-impact';
it('classifies matrix boundaries and unmeasured values',()=>{
  expect([impactQuadrant(4,60),impactQuadrant(5,61),impactQuadrant(3,60),impactQuadrant(1,61),impactQuadrant(null,30),impactQuadrant(5,null),impactQuadrant(6,30),impactQuadrant(5,0)]).toEqual(['HIGH_LOW','HIGH_HIGH','LOW_LOW','LOW_HIGH','UNRATED','UNRATED','UNRATED','UNRATED']);
  expect(['','3','0','3.5',null,5,6].map(readScore)).toEqual([null,3,null,null,null,5,null]);
});
