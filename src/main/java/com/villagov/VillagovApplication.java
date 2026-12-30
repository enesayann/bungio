package com.villagov;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class VillagovApplication {

    public static void main(String[] args) {
        SpringApplication.run(VillagovApplication.class, args);
    }
}
