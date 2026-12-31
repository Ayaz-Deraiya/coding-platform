package org.bhantar.contest.proctoring;

public record ProctoringPolicy(boolean camera,boolean tabSwitch,boolean fullscreen,boolean periodicPhotos,boolean facePresence,
                              boolean baseline,int photoInterval,int samplingSeconds,int graceSeconds,int incidentCooldownSeconds,double continuityThreshold,int warningThreshold,
                              boolean reviewRequired,int retentionDays,int availabilityWeight,int singleFaceWeight,int usableWeight) {
    public static ProctoringPolicy defaults(){return new ProctoringPolicy(true,true,true,true,true,true,60,2,6,60,0.65,3,true,30,40,35,25);}
    public boolean enabled(){return camera||tabSwitch||fullscreen;}
    public void validate(){
        if(photoInterval<30||photoInterval>300||photoInterval%30!=0||samplingSeconds<1||samplingSeconds>10||graceSeconds<3||graceSeconds>60||incidentCooldownSeconds<15||incidentCooldownSeconds>300||!Double.isFinite(continuityThreshold)||continuityThreshold<0.4||continuityThreshold>0.9||warningThreshold<1||warningThreshold>100||retentionDays<1||retentionDays>365
            ||availabilityWeight<0||singleFaceWeight<0||usableWeight<0||availabilityWeight+singleFaceWeight+usableWeight!=100
            ||((periodicPhotos||facePresence||baseline)&&!camera)||(baseline&&!facePresence)) throw new IllegalArgumentException("Invalid proctoring policy");
    }
}
