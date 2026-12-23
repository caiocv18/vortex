# Dead Letter Queue (DLQ) - Sistema VORTEX

## 📋 O que é Dead Letter Queue?

**Dead Letter Queue (DLQ)** é um conceito fundamental em sistemas de mensageria que atua como uma "fila de mensagens mortas" ou "fila de falhas". É um mecanismo de segurança que captura e isola mensagens que não puderam ser processadas com sucesso após um número determinado de tentativas.

### 🎯 Analogia Simples

Imagine o DLQ como um "hospital para mensagens doentes":
- Quando uma mensagem não consegue ser processada (está "doente")
- Ela é tentada algumas vezes (tratamento)
- Se não melhorar após várias tentativas, é enviada para um local especial (DLQ)
- Lá ela fica isolada para investigação posterior, sem afetar outras mensagens saudáveis

## 🏗️ Como o DLQ funciona no Sistema VORTEX

### Arquitetura do Sistema

```mermaid
graph TB
    subgraph "Sistema VORTEX"
        A["Cliente<br/>(Frontend)"] --> B["API Controller"]
        B --> C["MovimentoEstoqueService"]
        C --> D["SqsProducerService"]
    end
    
    subgraph "Amazon SQS"
        D --> E["Fila Principal<br/>(movimento-estoque-queue)"]
        E --> F["SqsConsumerService"]
        F --> G["Processamento<br/>da Mensagem"]
        
        G --> H{"Sucesso?"}
        H -->|Sim| I["✅ Concluído"]
        H -->|Não| J{"Recebida<br/>menos de 3 vezes?"}
        J -->|Sim| K["🔄 Volta para a fila"]
        J -->|Não| L["💀 Dead Letter Queue<br/>(movimento-estoque-dlq)"]
        K --> G
    end
    
    style L fill:#ff6b6b
    style I fill:#51cf66
```

### Filas DLQ Configuradas no Projeto

| Fila Principal | Dead Letter Queue | Propósito |
|---------------|-------------------|-----------|
| `vortex-movimento-estoque-queue` | `vortex-movimento-estoque-dlq` | Movimentações de estoque com falha |
| `vortex-notificacao-estoque-queue` | `vortex-notificacao-estoque-dlq` | Notificações que falharam |
| `vortex-auditoria-queue` | `vortex-auditoria-dlq` | Logs de auditoria com problema |

## 🚨 Quando uma Mensagem vai para o DLQ?

**O consumidor lança a exceção, e quem move a mensagem é o SQS.**

1. O contêiner do Spring só apaga a mensagem da fila quando o listener termina sem erro.
2. Se ele lança, a mensagem reaparece depois do *visibility timeout*.
3. Depois da terceira recepção sem sucesso (`maxReceiveCount = 3`), a política de *redrive* da fila a move para a DLQ, que a guarda por 14 dias.

A aplicação nunca escreve na DLQ. Capturar a exceção para "mandar para a DLQ" faria o contrário: o listener terminaria sem erro e a mensagem seria apagada.

**Na fila de movimentos, vale para toda falha, inclusive as de negócio.** Pode parecer que repetir não adianta quando falta estoque, mas a fila não garante a ordem: a entrada que cobre a saída pode chegar depois dela.

A fila de notificações ainda não segue a regra. O consumidor dela só escreve no log, e registra a própria falha em vez de lançá-la. Quem puser ali um envio de verdade tem de deixar a exceção subir.

## 🔁 E quando a mesma mensagem chega duas vezes?

O SQS entrega **pelo menos** uma vez. Uma mensagem que deu certo pode voltar, por exemplo quando a confirmação dela se perde. Gravar de novo dobraria o efeito no estoque.

O consumidor marca o `operationId` na tabela `operacao_processada`, na mesma transação do movimento:

- Se a marca já existe, ele termina sem gravar nada, e a mensagem sai da fila.
- Se o movimento falha, a marca é desfeita junto, e a tentativa seguinte pode gravar.
- Se as duas cópias chegam ao mesmo tempo, a segunda espera a primeira terminar.

A marca não sai quando alguém exclui o movimento: uma cópia atrasada não traz de volta o que uma pessoa desfez.

## 🔍 Cenários Práticos no Sistema VORTEX

| Cenário | O que acontece |
|---|---|
| Saída de 100 unidades com 5 em estoque | Volta para a fila. Se uma entrada chegar nesse meio-tempo, a saída é gravada. Senão, vai para a DLQ |
| Produto que não existe mais | Vai para a DLQ depois da terceira recepção |
| Banco fora do ar por alguns segundos | Volta para a fila e é gravada na tentativa seguinte |
| Entrada que passaria do saldo máximo | Vai para a DLQ depois da terceira recepção |
| Mensagem que já deu certo, entregue de novo | Não grava nada e sai da fila. O log guarda o conteúdo dela |
| Mensagem que deu certo na terceira recepção, com a confirmação perdida | O SQS a move para a DLQ sem passar pelo consumidor. Devolva-a à fila com o mesmo `operationId`, que ela não é gravada de novo. Lançar o movimento à mão o dobraria |
| Mensagem sem `operationId`, escrita à mão | Vai para a DLQ depois da terceira recepção: sem ele não dá para reconhecer a repetição |

Nada é gravado numa tentativa que falha: a transação é desfeita.

## 🛠️ Implementação Técnica

### O consumidor
```java
@SqsListener("${sqs.queue.movimento-estoque}")
@Transactional
public void processarMovimentoEstoque(@Payload MovimentoEstoqueMessageDTO message) {
    try {
        // ... recusa a mensagem sem operationId
        if (movimentoEstoqueRepository.marcarOperacao(message.getOperationId(), agora) == 0) {
            return; // Repetida: a operação já foi processada
        }
        // ... grava o movimento
    } catch (RuntimeException e) {
        throw new IllegalStateException("Movimento não processado. OperationId: " + message.getOperationId(), e);
    }
}
```

### A fila
```hcl
# infra/terraform/demo/messaging.tf
redrive_policy = jsonencode({
  deadLetterTargetArn = aws_sqs_queue.app_dlq[each.key].arn
  maxReceiveCount     = local.max_receive_count # 3
})
```

Numa fila criada à mão, sem essa política, a mensagem que falha volta sempre, até vencer a retenção.

### Como achar o motivo
A mensagem na DLQ é a original, sem o motivo da falha. Ele está no log da aplicação, na linha com o mesmo `operationId`.

Quando a falha vem de fora do consumidor, como o banco fora do ar, essa linha não existe. Procure pelo `MessageId` do SQS: o contêiner o escreve em toda falha, e a DLQ o conserva.

## 🎯 Benefícios do DLQ no Sistema VORTEX

### 1. **Isolamento de Problemas**
- Mensagens com erro não bloqueiam o processamento de mensagens válidas
- Sistema continua funcionando mesmo com algumas falhas

### 2. **Rastreabilidade**
- Cada mensagem tem um `operationId` único
- Logs detalhados do motivo da falha
- Facilita debugging e correção de problemas

### 3. **Recuperação de Dados**
- Mensagens no DLQ não são perdidas
- Podem ser reprocessadas após correção do problema
- Evita perda de dados importantes

### 4. **Monitoramento**
- Permite identificar padrões de falha
- Alertas quando DLQ tem muitas mensagens
- Métricas de saúde do sistema

## 📊 Monitoramento e Alertas

### Métricas Importantes
- **Número de mensagens no DLQ**: Indica problemas no sistema
- **Taxa de erro por tipo**: Identifica problemas recorrentes
- **Tempo de permanência no DLQ**: Mensagens muito antigas precisam atenção

### Exemplos de Alertas
```bash
# Alerta quando DLQ tem mais de 10 mensagens
if (dlq_message_count > 10) {
    send_alert("DLQ com muitas mensagens - investigar problemas")
}
```

## 🔧 Boas Práticas Implementadas

### 1. **Uma Estratégia só para Toda Falha**
- O consumidor lança, e o limite de tentativas é da fila
- Nenhum contador dentro da mensagem: cada entrega traz o corpo original

### 2. **Rastreio pelo `operationId`**
- Está na mensagem, no log da falha e no log do sucesso

## 🚀 Casos de Uso para Análise do DLQ

### 1. **Análise de Negócio**
- Identificar produtos com estoque frequentemente insuficiente
- Detectar tentativas de movimentação de produtos inexistentes
- Otimizar regras de estoque mínimo

### 2. **Análise Técnica**
- Identificar problemas de conectividade
- Detectar gargalos de performance
- Melhorar tratamento de erros

### 3. **Reprocessamento**
```java
// Exemplo de reprocessamento manual
public void reprocessarDLQ(String operationId) {
    // Buscar mensagem no DLQ
    // Corrigir problema identificado
    // Reenviar para fila principal
}
```

## 🎓 Resumo Executivo

**O DLQ no Sistema VORTEX é essencial porque:**

1. **Protege o Sistema**: Evita que mensagens problemáticas travem todo o processamento
2. **Preserva Dados**: Nenhuma informação é perdida, mesmo em caso de erro
3. **Facilita Debugging**: O `operationId` leva da mensagem ao motivo, no log
4. **Melhora Confiabilidade**: Sistema continua funcionando mesmo com falhas parciais
5. **Permite Recuperação**: Mensagens podem ser reprocessadas após correção

**Em termos simples**: O DLQ é como um "backup de segurança" que garante que nenhuma operação importante seja perdida, mesmo quando algo dá errado no sistema. 