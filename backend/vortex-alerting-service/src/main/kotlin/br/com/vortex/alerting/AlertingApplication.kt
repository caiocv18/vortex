package br.com.vortex.alerting

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication
@ConfigurationPropertiesScan
class AlertingApplication

fun main(args: Array<String>) {
    runApplication<AlertingApplication>(*args)
}
