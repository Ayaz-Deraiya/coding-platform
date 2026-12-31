package org.bhantar.contest.proctoring;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.UUID;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class EvidenceStore {
    private final Path root;
    private final ProctorSessionAccess keys;
    private final MinioClient objectStorage;
    private final String bucket;
    private final SecureRandom random=new SecureRandom();
    public EvidenceStore(@Value("${app.artifact-root}") String root,ProctorSessionAccess keys,
            @Value("${PROCTORING_S3_ENDPOINT:}") String endpoint,
            @Value("${PROCTORING_S3_BUCKET:}") String bucket,
            @Value("${PROCTORING_S3_ACCESS_KEY:}") String accessKey,
            @Value("${PROCTORING_S3_SECRET_KEY:}") String secretKey){
        this.root=Path.of(root).toAbsolutePath().normalize().resolve("proctoring");
        this.keys=keys;
        this.bucket=bucket;
        if(endpoint.isBlank()){
            if(!bucket.isBlank()||!accessKey.isBlank()||!secretKey.isBlank())throw new IllegalArgumentException("Evidence object storage endpoint required");
            objectStorage=null;
        }else{
            if(bucket.isBlank()||accessKey.isBlank()||secretKey.isBlank())throw new IllegalArgumentException("Evidence object storage requires a private bucket and credentials");
            objectStorage=MinioClient.builder().endpoint(endpoint).credentials(accessKey,secretKey).build();
        }
    }

    public byte[] validateJpeg(MultipartFile photo)throws Exception{
        if(photo.isEmpty()||photo.getSize()>300000||!"image/jpeg".equals(photo.getContentType()))throw new IllegalArgumentException("JPEG photo must be at most 300 KB");
        byte[] input=photo.getBytes();
        try(var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))){
            var readers=ImageIO.getImageReaders(stream);if(!readers.hasNext())throw new IllegalArgumentException("Invalid JPEG photo");
            var reader=readers.next();try{
                reader.setInput(stream,true,true);
                if(!reader.getFormatName().equalsIgnoreCase("JPEG")||reader.getWidth(0)>1024||reader.getHeight(0)>768||reader.getWidth(0)<1||reader.getHeight(0)<1)throw new IllegalArgumentException("Invalid photo dimensions or format");
                var image=reader.read(0);var output=new ByteArrayOutputStream();
                if(!ImageIO.write(image,"JPEG",output)||output.size()>300000)throw new IllegalArgumentException("Unable to encode bounded evidence");
                return output.toByteArray();
            }finally{reader.dispose();}
        }
    }

    public String write(UUID id,byte[] photo)throws Exception{
        byte[] nonce=new byte[12];random.nextBytes(nonce);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(keys.encryptionKey(),"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(id.toString().getBytes(StandardCharsets.UTF_8));
        byte[] encrypted=cipher.doFinal(photo);
        byte[] stored=ByteBuffer.allocate(nonce.length+encrypted.length).put(nonce).put(encrypted).array();
        String key=id+".enc";
        if(objectStorage!=null){
            objectStorage.putObject(PutObjectArgs.builder().bucket(bucket).object(key).contentType("application/octet-stream")
                .stream(new ByteArrayInputStream(stored),stored.length,-1).build());
            return "s3:"+key;
        }
        Files.createDirectories(root);
        Files.write(path(key),stored);
        return key;
    }

    public byte[] read(UUID id,String key)throws Exception{
        byte[] stored;
        if(key.startsWith("s3:")){
            try(var input=remote().getObject(GetObjectArgs.builder().bucket(bucket).object(validKey(key.substring(3))).build())){
                stored=input.readNBytes(300029);
            }
        }else stored=Files.readAllBytes(path(key));
        if(stored.length<28||stored.length>300028)throw new IllegalArgumentException("Invalid encrypted evidence size");
        ByteBuffer buffer=ByteBuffer.wrap(stored);byte[] nonce=new byte[12];buffer.get(nonce);byte[] encrypted=new byte[buffer.remaining()];buffer.get(encrypted);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(keys.encryptionKey(),"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(id.toString().getBytes(StandardCharsets.UTF_8));return cipher.doFinal(encrypted);
    }
    public void delete(String key)throws Exception{
        if(key.startsWith("s3:"))remote().removeObject(RemoveObjectArgs.builder().bucket(bucket).object(validKey(key.substring(3))).build());
        else Files.deleteIfExists(path(key));
    }
    private MinioClient remote(){if(objectStorage==null)throw new IllegalStateException("Evidence object storage is not configured");return objectStorage;}
    private String validKey(String key){if(!key.matches("[0-9a-f-]{36}\\.enc"))throw new IllegalArgumentException("Invalid evidence object key");return key;}
    private Path path(String key){return root.resolve(validKey(key)).normalize();}
}
