package io.votee.campaign;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

import io.votee.platform.PlatformConfiguration;
import io.votee.platform.auth.AuthConfiguration;
import io.votee.platform.internal.InternalAuthConfiguration;

/** campaign-service: owns campaigns, candidates, rule sets and their lifecycle. */
@SpringBootApplication
@ConfigurationPropertiesScan
@Import({PlatformConfiguration.class, AuthConfiguration.class, InternalAuthConfiguration.class})
public class CampaignApplication {
    public static void main(String[] args) {
        SpringApplication.run(CampaignApplication.class, args);
    }
}
