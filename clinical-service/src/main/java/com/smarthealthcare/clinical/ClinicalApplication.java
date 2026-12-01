package com.smarthealthcare.clinical;

import com.smarthealthcare.document.Prescription;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@EntityScan(basePackageClasses = Prescription.class)
public class ClinicalApplication {
    public static void main(String[] args) { SpringApplication.run(ClinicalApplication.class, args); }
}
