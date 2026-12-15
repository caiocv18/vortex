package br.com.vortex.application.service;

import br.com.vortex.application.dto.ConfiguracaoMensageriaDTO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Diz qual mensageria a aplicação usa, sem falar com broker nenhum. O {@link QueueMonitoringService} não serve para
 * isso: {@code obterStatusSistema} publica uma mensagem de teste a cada chamada, {@code listarFilas} devolve
 * contagens fixas, e o tipo de broker dele cai em {@code none} com o Kafka ligado.
 */
@Service
public class ConfiguracaoMensageriaService {

    private final ConfiguracaoMensageriaDTO configuracao;

    public ConfiguracaoMensageriaService(MessageBrokerService brokerEmUso,
                                         @Value("${rabbitmq.enabled:false}") boolean rabbitmqEnabled,
                                         @Value("${kafka.enabled:false}") boolean kafkaEnabled,
                                         @Value("${sqs.enabled:false}") boolean sqsEnabled) {
        this.configuracao = new ConfiguracaoMensageriaDTO(
                brokerEmUso.getType(), rabbitmqEnabled, kafkaEnabled, sqsEnabled);
    }

    /** A configuração com que a aplicação subiu; não muda em execução. */
    public ConfiguracaoMensageriaDTO ler() {
        return configuracao;
    }
}
