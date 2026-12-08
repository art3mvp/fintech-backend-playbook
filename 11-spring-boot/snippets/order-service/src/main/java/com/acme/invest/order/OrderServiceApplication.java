package com.acme.invest.order;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/**
 * @SpringBootApplication = @SpringBootConfiguration + @EnableAutoConfiguration + @ComponentScan
 * (of this package and below). Keep this class in the root package and keep it thin: every slice
 * test (@WebMvcTest, @DataJpaTest...) also loads it, so @Enable* annotations or heavy @Bean methods
 * here leak into every slice. Put them in dedicated @Configuration classes instead.
 */
@SpringBootApplication
@ConfigurationPropertiesScan            // registers @ConfigurationProperties records in this package tree
public class OrderServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }

    @Bean
    Clock clock() {                     // injectable clock: tests can pin time with Clock.fixed(...)
        return Clock.systemUTC();
    }
}
