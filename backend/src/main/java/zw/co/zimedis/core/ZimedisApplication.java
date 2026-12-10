package zw.co.zimedis.core;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ZimedisApplication {
    public static void main(String[] args) {
        SpringApplication.run(ZimedisApplication.class, args);
    }
}
