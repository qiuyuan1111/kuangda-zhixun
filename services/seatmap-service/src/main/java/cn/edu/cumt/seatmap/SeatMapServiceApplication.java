package cn.edu.cumt.seatmap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

@SpringBootApplication
@ComponentScan(
        basePackages = "cn.edu.cumt.seatmap",
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.REGEX,
                pattern = "cn\\.edu\\.cumt\\.seatmap\\.(api|infrastructure)\\..*"))
public class SeatMapServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(SeatMapServiceApplication.class, args);
    }
}
