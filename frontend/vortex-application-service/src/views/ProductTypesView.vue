<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useProductTypeStore } from '@/stores/productType'
import { useForm } from 'vee-validate'
import * as yup from 'yup'
import type { TipoProdutoDTO } from '@/api'
import { gotNoAnswer, noAnswerMessage, refusalMessage } from '@/utils/apiError'
import StaleListAlert from '@/components/StaleListAlert.vue'

const productTypeStore = useProductTypeStore()

const dialog = ref(false)
const saveError = ref('')
// Gravação ou exclusão no ar, que trava o diálogo. O loading da store não serve: a busca da lista também o liga
const sending = ref(false)
const deleteDialog = ref(false)
const deleteError = ref('')
const editMode = ref(false)
const selectedProductType = ref<TipoProdutoDTO | null>(null)
const search = ref('')

// Schema de validação
const schema = yup.object({
  nome: yup.string().required('Nome é obrigatório').min(3, 'Nome deve ter pelo menos 3 caracteres')
    .max(255, 'Nome deve ter no máximo 255 caracteres')
})

const { handleSubmit, resetForm, defineField, errors } = useForm({
  validationSchema: schema
})

const [nome, nomeProps] = defineField('nome')

// Headers da tabela
const headers = [
  { title: 'ID', key: 'id', sortable: true },
  { title: 'Nome', key: 'nome', sortable: true },
  { title: 'Ações', key: 'actions', sortable: false }
]

// Filtro de busca
const filteredProductTypes = computed(() => {
  if (!search.value) return productTypeStore.productTypes
  return productTypeStore.productTypes.filter(pt =>
    pt.nome?.toLowerCase().includes(search.value.toLowerCase())
  )
})

onMounted(() => {
  void productTypeStore.fetchProductTypes()
})

const openDialog = (productType?: TipoProdutoDTO) => {
  saveError.value = ''
  if (productType) {
    editMode.value = true
    selectedProductType.value = productType
    nome.value = productType.nome || ''
  } else {
    editMode.value = false
    selectedProductType.value = null
    resetForm()
  }
  dialog.value = true
}

const closeDialog = () => {
  dialog.value = false
  resetForm()
  selectedProductType.value = null
}

const openDeleteDialog = (productType: TipoProdutoDTO) => {
  selectedProductType.value = productType
  deleteError.value = ''
  deleteDialog.value = true
}

const onSubmit = handleSubmit(async (values) => {
  // O botão em carregamento só bloqueia o mouse: o Enter repetido chega aqui com a primeira gravação no ar
  if (sending.value) return
  sending.value = true
  saveError.value = ''
  try {
    if (editMode.value && selectedProductType.value?.id) {
      await productTypeStore.updateProductType(selectedProductType.value.id, {
        id: selectedProductType.value.id,
        nome: values.nome
      })
    } else {
      await productTypeStore.createProductType({
        nome: values.nome
      })
    }
    closeDialog()
  } catch (error) {
    // Só o texto: o erro do axios leva a requisição, com o token no cabeçalho
    console.error('Erro ao salvar tipo de produto:', String(error))
    if (gotNoAnswer(error)) {
      // Pode ter gravado: quem diz é a lista. O diálogo espera por ela, que uma resposta atrasada trocaria inteira
      await productTypeStore.fetchProductTypes()
      saveError.value = noAnswerMessage('O tipo de produto pode ter sido gravado', 'procure por ele', productTypeStore.error)
    } else {
      saveError.value = refusalMessage(error, 'Não foi possível salvar o tipo de produto.')
    }
  } finally {
    sending.value = false
  }
})

const deleteProductType = async () => {
  if (selectedProductType.value?.id && !sending.value) {
    sending.value = true
    deleteError.value = ''
    try {
      await productTypeStore.deleteProductType(selectedProductType.value.id)
      deleteDialog.value = false
      selectedProductType.value = null
    } catch (error) {
      console.error('Erro ao excluir tipo de produto:', String(error))
      if (gotNoAnswer(error)) {
        await productTypeStore.fetchProductTypes()
        deleteError.value = noAnswerMessage('O tipo de produto pode ter sido excluído', 'confira a lista', productTypeStore.error)
      } else {
        deleteError.value = refusalMessage(error, 'Não foi possível concluir a exclusão.')
      }
    } finally {
      sending.value = false
    }
  }
}
</script>

<template>
  <!-- Sem margem no título: o gap do grid do Vuetify 4 (24px) já separa o título do card -->
  <v-container fluid class="pa-4">
    <v-row>
      <v-col cols="12">
        <h1 class="text-headline-large">Tipos de Produto</h1>
      </v-col>
    </v-row>

    <v-row>
      <v-col cols="12">
        <!-- Fora do card, que corta o que passa dele e não deixaria o aviso acompanhar a rolagem -->
        <StaleListAlert v-if="productTypeStore.error" :loading="productTypeStore.loading" @reload="productTypeStore.fetchProductTypes()" />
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
                  Novo Tipo de Produto
                </v-btn>
              </v-col>
            </v-row>
          </v-card-title>

          <v-card-text>
            <v-data-table
              :headers="headers"
              :items="filteredProductTypes"
              :loading="productTypeStore.loading"
              class="elevation-1"
            >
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
            </v-data-table>
          </v-card-text>
        </v-card>
      </v-col>
    </v-row>

    <!-- Dialog de criação/edição -->
    <v-dialog v-model="dialog" max-width="500px" :persistent="sending">
      <v-card>
        <v-card-title>
          <span class="text-headline-small">{{ editMode ? 'Editar' : 'Novo' }} Tipo de Produto</span>
        </v-card-title>
        <v-card-text>
          <v-form @submit.prevent="onSubmit">
            <v-text-field
              v-model="nome"
              v-bind="nomeProps"
              :error-messages="errors.nome"
              label="Nome do Tipo de Produto"
              required
            ></v-text-field>
          </v-form>
          <v-alert v-if="saveError" type="error" variant="tonal" class="mt-3">
            {{ saveError }}
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer></v-spacer>
          <v-btn variant="text" :disabled="sending" @click="closeDialog">Cancelar</v-btn>
          <!-- tabindex: em carregamento o v-btn sai da ordem do Tab mesmo focado, e o foco iria para fora do diálogo -->
          <v-btn
            color="primary"
            variant="elevated"
            @click="onSubmit"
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
          Tem certeza que deseja excluir o tipo de produto "{{ selectedProductType?.nome }}"?
          <v-alert v-if="deleteError" type="error" variant="tonal" class="mt-3">
            {{ deleteError }}
          </v-alert>
          <v-alert v-else type="warning" variant="tonal" class="mt-3">
            Esta ação não pode ser desfeita. Um tipo com produtos associados não pode ser excluído.
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer></v-spacer>
          <v-btn variant="text" :disabled="sending" @click="deleteDialog = false">Cancelar</v-btn>
          <v-btn
            color="error"
            variant="elevated"
            @click="deleteProductType"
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