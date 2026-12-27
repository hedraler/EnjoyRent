package com.enjoyrent.booking.service;

import java.io.IOException;
import java.nio.file.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.*;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/** 只接受本地隔离测试目录预先创建的一次性故障信号，无 HTTP 入口。 */
@Component
public class TradeDrill {
    private final Path folder;
    public TradeDrill(Environment env,@Value("${ms.drill-dir:}") String path){
        folder=!path.isBlank() && env.acceptsProfiles(Profiles.of("demo & !prod"))?Path.of(path):null;
    }
    public boolean paused(String key){return folder!=null && Files.isRegularFile(folder.resolve(key));}
    public void checkpoint(String key){
        if(folder==null || !Files.isRegularFile(folder.resolve(key)))return;
        try{
            Files.move(folder.resolve(key),folder.resolve(key+".observed"),StandardCopyOption.REPLACE_EXISTING);
            if(key.equals("after-reserve")){
                for(int i=0;i<300 && Files.exists(folder.resolve(key+".observed"));i++)Thread.sleep(100);
            }
        }catch(NoSuchFileException consumed){return;}
        catch(IOException failure){throw new IllegalStateException(failure);}
        catch(InterruptedException stop){Thread.currentThread().interrupt();}
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"本机中断恢复演练");
    }
}
