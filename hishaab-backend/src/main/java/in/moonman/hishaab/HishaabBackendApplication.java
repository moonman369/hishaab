package in.moonman.hishaab;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableAsync
@EnableScheduling
public class HishaabBackendApplication {

    public static void main(String[] args) {
        // All dates use explicit zones (UTC storage, IST for "today"); never the machine's. On Windows the JVM
        // default can be the legacy id "Asia/Calcutta", which Postgres 16 rejects at connect time.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(HishaabBackendApplication.class, args);
    }
}
