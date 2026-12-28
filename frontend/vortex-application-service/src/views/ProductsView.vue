<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, watch } from 'vue'
import { useProductStore } from '@/stores/product'
import { useProductTypeStore } from '@/stores/productType'
import { useForm } from 'vee-validate'
import * as yup from 'yup'
import type { ProdutoDTO } from '@/api'
import { gotNoAnswer, noAnswerMessage, refusalMessage } from '@/utils/apiError'
import StaleListAlert from '@/components/StaleListAlert.vue'
import {
  ITEMS_PER_PAGE_OPTIONS,
  SEARCH_DEBOUNCE_MS,
  isSameTableState,
  type TableOptions,
} from '@/stores/pagination'

const productStore = useProductStore()
const productTypeStore = useProductTypeStore()

const dialog = ref(false)
const saveError = ref('')
// Gravação ou exclusão no ar, que trava o diálogo. O loading da store não serve: a busca da lista também o liga
const sending = ref(false)
const deleteDialog = ref(false)
const deleteError = ref('')
const editMode = ref(false)
const selectedProduct = ref<ProdutoDTO | null>(null)
// search é o que está no campo; searchQuery, o texto que já foi para o servidor (com debounce).
// A tabela recebe searchQuery: ao mudar, ela volta para a página 1 e emite update:options.
const search = ref(productStore.q)
const searchQuery = ref(productStore.q)
let searchTimer: ReturnType<typeof setTimeout> | undefined

watch(search, (text) => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    searchQuery.value = (text ?? '').trim()
  }, SEARCH_DEBOUNCE_MS)
})

onBeforeUnmount(() => clearTimeout(searchTimer))

// Toda paginação, ordenação e busca passa por aqui. A primeira emissão (na montagem) sempre busca;
// depois, só quando as opções diferem da página que a store já pediu. Por isso a tabela recebe
// page, items-per-page e sort-by em mão única (sem v-model): com v-model, o Vuetify grava a store
// antes de emitir update:options, a comparação dá igual e nada é buscado. Assim a store só muda
// dentro do fetch; quando ela muda a página sozinha (volta depois de uma exclusão), a tabela
// reemite as opções, que já batem com a store e são ignoradas.
let firstLoad = true
const loadItems = (options: TableOptions) => {
  if (!firstLoad && isSameTableState(options, productStore)) return
  firstLoad = false
  void productStore.fetchProducts({
    page: options.page,
    itemsPerPage: options.itemsPerPage,
    sortBy: options.sortBy,
    q: options.search ?? '',
  })
}

// Schema de validação
const schema = yup.object({
  descricao: yup.string().required('Descrição é obrigatória').min(3, 'Descrição deve ter pelo menos 3 caracteres')
    .max(255, 'Descrição deve ter no máximo 255 caracteres'),
  valorFornecedor: yup.number().typeError('Valor do fornecedor é obrigatório')
    .required('Valor do fornecedor é obrigatório').positive('Valor deve ser positivo')
    .test('centavos', 'Valor deve ter no máximo 2 casas decimais',
      (valor) => valor === undefined || Number(valor.toFixed(2)) === valor),
  tipoProdutoId: yup.number().required('Tipo de produto é obrigatório')
})

const { handleSubmit, resetForm, defineField, errors } = useForm({
  validationSchema: schema
})

const [descricao, descricaoProps] = defineField('descricao')
const [valorFornecedor, valorFornecedorProps] = defineField('valorFornecedor')
const [tipoProdutoId, tipoProdutoIdProps] = defineField('tipoProdutoId')

// Headers da tabela. As keys ordenáveis são propriedades da entidade Produto (o sort vai para o
// servidor como key,asc|desc); o tipo é um nome resolvido no front e não ordena.
const headers = [
  { title: 'ID', key: 'id', sortable: true },
  { title: 'Descrição', key: 'descricao', sortable: true },
  { title: 'Tipo', key: 'tipo', sortable: false },
  { title: 'Valor Fornecedor', key: 'valorFornecedor', sortable: true },
  { title: 'Estoque', key: 'quantidadeEmEstoque', sortable: true },
  { title: 'Ações', key: 'actions', sortable: false }
]

// A página de produtos vem do @update:options da tabela; aqui só os tipos, para o nome e o select
onMounted(async () => {
  await productTypeStore.fetchProductTypes()
})

// Sem os tipos a tela também não serve: o nome vira N/A, e o formulário não tem o que escolher
const reloadFailedLists = () => {
  if (productStore.error) void productStore.fetchProducts()
  if (productTypeStore.error) void productTypeStore.fetchProductTypes()
}

const openDialog = (product?: ProdutoDTO) => {
  saveError.value = ''
  if (product) {
    editMode.value = true
    selectedProduct.value = product
    descricao.value = product.descricao || ''
    valorFornecedor.value = product.valorFornecedor || 0
    tipoProdutoId.value = product.tipoProdutoId || 0
  } else {
    editMode.value = false
    selectedProduct.value = null
    resetForm()
  }
  dialog.value = true
}

const closeDialog = () => {
  dialog.value = false
  resetForm()
  selectedProduct.value = null
}

const openDeleteDialog = (product: ProdutoDTO) => {
  selectedProduct.value = product
  deleteError.value = ''
  deleteDialog.value = true
}

const onSubmit = handleSubmit(async (values) => {
  // O botão em carregamento só bloqueia o mouse: o Enter repetido chega aqui com a primeira gravação no ar
  if (sending.value) return
  sending.value = true
  saveError.value = ''
  try {
    if (editMode.value && selectedProduct.value?.id) {
      // Sem o saldo: só os movimentos mexem nele, e o que está na tela pode já ter mudado
      await productStore.updateProduct(selectedProduct.value.id, {
        id: selectedProduct.value.id,
        descricao: values.descricao,
        valorFornecedor: values.valorFornecedor,
        tipoProdutoId: values.tipoProdutoId
      })
    } else {
      await productStore.createProduct({
        descricao: values.descricao,
        valorFornecedor: values.valorFornecedor,
        tipoProdutoId: values.tipoProdutoId
      })
    }
    closeDialog()
  } catch (error) {
    // Só o texto: o erro do axios leva a requisição, com o token no cabeçalho
    console.error('Erro ao salvar produto:', String(error))
    if (gotNoAnswer(error)) {
      // Pode ter gravado, e a descrição se repete sem reclamação: tentar de novo no escuro cria um segundo produto.
      // "Procure", e não "confira a lista": ela continua na página e na pesquisa em que estava
      await productStore.fetchProducts()
      saveError.value = noAnswerMessage('O produto pode ter sido gravado', 'procure por ele', productStore.error)
    } else {
      saveError.value = refusalMessage(error, 'Não foi possível salvar o produto.')
    }
  } finally {
    sending.value = false
  }
})

const deleteProduct = async () => {
  if (selectedProduct.value?.id && !sending.value) {
    sending.value = true
    deleteError.value = ''
    try {
      await productStore.deleteProduct(selectedProduct.value.id)
      deleteDialog.value = false
      selectedProduct.value = null
    } catch (error) {
      console.error('Erro ao excluir produto:', String(error))
      if (gotNoAnswer(error)) {
        await productStore.fetchProducts()
        deleteError.value = noAnswerMessage('O produto pode ter sido excluído', 'confira a lista', productStore.error)
      } else {
        deleteError.value = refusalMessage(error, 'Não foi possível concluir a exclusão.')
      }
    } finally {
      sending.value = false
    }
  }
}

const formatCurrency = (value: number | undefined) => {
  if (value === undefined) return 'R$ 0,00'
  return new Intl.NumberFormat('pt-BR', {
    style: 'currency',
    currency: 'BRL'
  }).format(value)
}

const getProductTypeName = (typeId: number | undefined) => {
  if (!typeId) return 'N/A'
  const type = productTypeStore.productTypes.find(t => t.id === typeId)
  return type?.nome || 'N/A'
}
</script>

<template>
  <!-- Sem margem no título: o gap do grid do Vuetify 4 (24px) já separa o título do card -->
  <v-container fluid class="pa-4">
    <v-row>
      <v-col cols="12">
        <h1 class="text-headline-large">Produtos</h1>
      </v-col>
    </v-row>

    <v-row>
      <v-col cols="12">
        <!-- Fora do card, que corta o que passa dele e não deixaria o aviso acompanhar a rolagem -->
        <StaleListAlert
          v-if="productStore.error || productTypeStore.error"
          :loading="productStore.loading || productTypeStore.loading"
          @reload="reloadFailedLists"
        />
        <v-card>
          <v-card-title>
            <v-row class="align-center">
              <v-col cols="12" md="6">
                <v-text-field
                  v-model="search"
                  append-icon="mdi-magnify"
                  label="Pesquisar"
                  single-line
                  hide-details
                  variant="outlined"
                  density="compact"
                ></v-text-field>
              </v-col>
              <v-col cols="12" md="6" class="text-right">
                <v-btn
                  color="primary"
                  @click="openDialog()"
                  prepend-icon="mdi-plus"
                >
                  Novo Produto
                </v-btn>
              </v-col>
            </v-row>
          </v-card-title>

          <v-card-text>
            <v-data-table-server
              :page="productStore.page"
              :items-per-page="productStore.itemsPerPage"
              :sort-by="productStore.sortBy"
              :headers="headers"
              :items="productStore.items"
              :items-length="productStore.totalItems"
              :items-per-page-options="ITEMS_PER_PAGE_OPTIONS"
              :loading="productStore.loading"
              :search="searchQuery"
              class="elevation-1"
              @update:options="loadItems"
            >
              <template v-slot:item.tipo="{ item }">
                {{ getProductTypeName(item.tipoProdutoId) }}
              </template>
              <template v-slot:item.valorFornecedor="{ item }">
                {{ formatCurrency(item.valorFornecedor) }}
              </template>
              <template v-slot:item.quantidadeEmEstoque="{ item }">
                <v-chip
                  :color="(item.quantidadeEmEstoque || 0) < 10 ? 'error' : 'success'"
                  size="small"
                >
                  {{ item.quantidadeEmEstoque || 0 }}
                </v-chip>
              </template>
              <template v-slot:item.actions="{ item }">
                <v-btn
                  icon
                  size="small"
                  variant="text"
                  @click="openDialog(item)"
                >
                  <v-icon>mdi-pencil</v-icon>
                </v-btn>
                <v-btn
                  icon
                  size="small"
                  variant="text"
                  color="error"
                  @click="openDeleteDialog(item)"
                >
                  <v-icon>mdi-delete</v-icon>
                </v-btn>
              </template>
            </v-data-table-server>
          </v-card-text>
        </v-card>
      </v-col>
    </v-row>

    <!-- Dialog de criação/edição -->
    <v-dialog v-model="dialog" max-width="600px" :persistent="sending">
      <v-card>
        <v-card-title>
          <span class="text-headline-small">{{ editMode ? 'Editar' : 'Novo' }} Produto</span>
        </v-card-title>
        <v-card-text>
          <v-form id="product-form" @submit.prevent="onSubmit">
            <v-text-field
              v-model="descricao"
              v-bind="descricaoProps"
              :error-messages="errors.descricao"
              label="Descrição do Produto"
              required
            ></v-text-field>

            <v-text-field
              v-model.number="valorFornecedor"
              v-bind="valorFornecedorProps"
              :error-messages="errors.valorFornecedor"
              label="Valor do Fornecedor"
              prefix="R$"
              type="number"
              step="0.01"
              required
            ></v-text-field>

            <v-select
              v-model="tipoProdutoId"
              v-bind="tipoProdutoIdProps"
              :error-messages="errors.tipoProdutoId"
              :items="productTypeStore.productTypes"
              item-title="nome"
              item-value="id"
              label="Tipo de Produto"
              required
            ></v-select>

            <v-alert
              v-if="editMode"
              type="info"
              variant="tonal"
              class="mt-3"
            >
              Estoque atual: {{ selectedProduct?.quantidadeEmEstoque || 0 }} unidades
            </v-alert>
          </v-form>
          <v-alert v-if="saveError" type="error" variant="tonal" class="mt-3">
            {{ saveError }}
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer></v-spacer>
          <v-btn variant="text" :disabled="sending" @click="closeDialog">Cancelar</v-btn>
          <!-- type e form: sem um botão de envio, o Enter não manda um formulário de mais de um campo.
               tabindex: em carregamento o v-btn sai da ordem do Tab mesmo focado, e o foco iria para fora do diálogo -->
          <v-btn
            type="submit"
            form="product-form"
            color="primary"
            variant="elevated"
            :loading="sending"
            tabindex="0"
          >
            {{ editMode ? 'Salvar' : 'Criar' }}
          </v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Dialog de confirmação de exclusão. Com a requisição no ar ele não fecha: a resposta é deste item -->
    <v-dialog v-model="deleteDialog" max-width="400px" :persistent="sending">
      <v-card>
        <v-card-title class="text-headline-small">Confirmar Exclusão</v-card-title>
        <v-card-text>
          Tem certeza que deseja excluir o produto "{{ selectedProduct?.descricao }}"?
          <v-alert v-if="deleteError" type="error" variant="tonal" class="mt-3">
            {{ deleteError }}
          </v-alert>
          <v-alert v-else type="warning" variant="tonal" class="mt-3">
            Esta ação não pode ser desfeita. Um produto com movimentos de estoque não pode ser excluído.
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer></v-spacer>
          <v-btn variant="text" :disabled="sending" @click="deleteDialog = false">Cancelar</v-btn>
          <v-btn
            color="error"
            variant="elevated"
            @click="deleteProduct"
            :loading="sending"
            tabindex="0"
          >
            Excluir
          </v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </v-container>
</template> 