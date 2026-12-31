let detector:Promise<typeof import('@vladmandic/face-api')>|null=null;
let descriptor:Promise<void>|null=null;
let landmarks:Promise<void>|null=null;

async function load(withDescriptor:boolean,withLandmarks:boolean){
  if(!detector)detector=import('@vladmandic/face-api').then(async face=>{const runtime=face.tf as unknown as {ready?:()=>Promise<void>};await runtime.ready?.();await face.nets.tinyFaceDetector.loadFromUri('/models/face-api');return face;}).catch(error=>{detector=null;throw error;});
  const face=await detector;
  if((withLandmarks||withDescriptor)&&!landmarks)landmarks=face.nets.faceLandmark68TinyNet.loadFromUri('/models/face-api').then(()=>{}).catch(error=>{landmarks=null;throw error;});
  if(withDescriptor&&!descriptor)descriptor=Promise.all([landmarks,face.nets.faceRecognitionNet.loadFromUri('/models/face-api')]).then(()=>{}).catch(error=>{descriptor=null;throw error;});
  if(withLandmarks)await landmarks;
  if(withDescriptor)await descriptor;
  return face;
}

export function frameMetrics(video:HTMLVideoElement):{quality:number;brightness:number} {
  if(video.readyState<2||!video.videoWidth)return {quality:0,brightness:0};
  const canvas=document.createElement('canvas');canvas.width=80;canvas.height=60;
  const context=canvas.getContext('2d',{willReadFrequently:true});if(!context)return {quality:0,brightness:0};
  context.drawImage(video,0,0,80,60);const pixels=context.getImageData(0,0,80,60).data;
  let sum=0,square=0;for(let i=0;i<pixels.length;i+=4){const luminance=.2126*pixels[i]+.7152*pixels[i+1]+.0722*pixels[i+2];sum+=luminance;square+=luminance*luminance;}
  const count=pixels.length/4,mean=sum/count,contrast=Math.sqrt(Math.max(0,square/count-mean*mean));
  return {quality:Math.max(0,Math.min(1,Math.min(mean/55,(255-mean)/55,contrast/18))),brightness:mean/255};
}

export function frameQuality(video:HTMLVideoElement):number {
  return frameMetrics(video).quality;
}

function headTurnScore(landmarks:import('@vladmandic/face-api').FaceLandmarks68):number {
  const center=(points:import('@vladmandic/face-api').Point[])=>({
    x:points.reduce((total,point)=>total+point.x,0)/points.length,
    y:points.reduce((total,point)=>total+point.y,0)/points.length
  });
  const left=center(landmarks.getLeftEye()),right=center(landmarks.getRightEye());
  const nose=landmarks.getNose();
  const noseTip=nose[Math.floor(nose.length*.75)];
  const eyeDistance=Math.hypot(right.x-left.x,right.y-left.y);
  if(!noseTip||!Number.isFinite(eyeDistance)||eyeDistance===0)return 0;
  return Math.min(1,Math.abs(noseTip.x-(left.x+right.x)/2)/eyeDistance);
}

export async function analyze(video:HTMLVideoElement,withDescriptor:boolean,withHeadPose=false,readingMode=false){
  const {quality,brightness}=frameMetrics(video),face=await load(withDescriptor,withHeadPose);
  if(video.readyState<2||!video.videoWidth)return {quality,brightness,faces:0,descriptor:undefined,headTurnScore:undefined};
  const options=new face.TinyFaceDetectorOptions({inputSize:224,scoreThreshold:.5});
  if(withDescriptor&&quality>=.5){const results=await face.detectAllFaces(video,options).withFaceLandmarks(true).withFaceDescriptors();return {quality,brightness,faces:results.length,descriptor:results.length===1?new Float32Array(results[0].descriptor):undefined,headTurnScore:results.length===1?headTurnScore(results[0].landmarks):undefined};}
  if(withHeadPose){const results=await face.detectAllFaces(video,options).withFaceLandmarks(true);return {quality,brightness,faces:results.length,descriptor:undefined,headTurnScore:results.length===1?headTurnScore(results[0].landmarks):undefined};}
  const results=await face.detectAllFaces(video,options);
  if(readingMode&&results.length===0&&quality>=.45) {
    // Recheck a missed frame at higher resolution before reporting absence.
    const retry=await face.detectSingleFace(video,new face.TinyFaceDetectorOptions({inputSize:416,scoreThreshold:.32}));
    if(retry)return {quality,brightness,faces:1,descriptor:undefined,headTurnScore:undefined};
  }
  return {quality,brightness,faces:results.length,descriptor:undefined,headTurnScore:undefined};
}

export function continuityDistance(first:Float32Array,second:Float32Array):number{let sum=0;for(let i=0;i<first.length;i++)sum+=(first[i]-second[i])**2;return Math.sqrt(sum);}
export async function photograph(video:HTMLVideoElement):Promise<Blob|null>{
  if(video.readyState<2||!video.videoWidth||!video.videoHeight)return null;
  const canvas=document.createElement('canvas'),ratio=Math.min(640/video.videoWidth,480/video.videoHeight,1);canvas.width=Math.max(1,Math.round(video.videoWidth*ratio));canvas.height=Math.max(1,Math.round(video.videoHeight*ratio));const context=canvas.getContext('2d');if(!context)return null;context.drawImage(video,0,0,canvas.width,canvas.height);
  return new Promise(resolve=>canvas.toBlob(resolve,'image/jpeg',.72));
}
