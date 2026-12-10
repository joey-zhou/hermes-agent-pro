package io.github.joeyzhou.hermes;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
@MapperScan("io.github.joeyzhou.hermes.**.mapper")
public class HermesProApplication {

    public static void main(String[] args) {
        SpringApplication.run(HermesProApplication.class, args);
    }
}
