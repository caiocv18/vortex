# LucroPorProdutoDTO

DTO para o relatório de lucro por produto

## Properties

Name | Type | Description | Notes
------------ | ------------- | ------------- | -------------
**descricao** | **string** | Descrição do produto | [optional] [default to undefined]
**id** | **number** | ID do produto | [optional] [default to undefined]
**lucroTotal** | **number** | Lucro total | [optional] [default to undefined]
**receitaTotal** | **number** | Receita total: a soma do que cada saída vendeu, com o preço gravado nela | [optional] [default to undefined]
**totalUnidadesVendidas** | **number** | Total de unidades vendidas | [optional] [default to undefined]

## Example

```typescript
import { LucroPorProdutoDTO } from './api';

const instance: LucroPorProdutoDTO = {
    descricao,
    id,
    lucroTotal,
    receitaTotal,
    totalUnidadesVendidas,
};
```

[[Back to Model list]](../README.md#documentation-for-models) [[Back to API list]](../README.md#documentation-for-api-endpoints) [[Back to README]](../README.md)
