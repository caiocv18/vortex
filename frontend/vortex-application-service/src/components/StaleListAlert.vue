<script setup lang="ts">
// Sem este aviso, a tela mostraria a lista antiga, ou uma lista vazia, como se fosse a atual
defineProps<{ loading: boolean }>()
defineEmits<{ reload: [] }>()
</script>

<template>
  <!-- text-high-emphasis: a frase e o botão ficam na cor de texto normal; a cor do aviso fica no ícone e no fundo -->
  <v-alert type="warning" variant="tonal" class="stale-list-alert mb-4">
    <span class="text-high-emphasis">Não foi possível carregar a lista. O que aparece abaixo pode estar desatualizado.</span>
    <template #append>
      <v-btn variant="text" class="text-high-emphasis" :loading="loading" tabindex="0" @click="$emit('reload')">
        Recarregar a lista
      </v-btn>
    </template>
  </v-alert>
</template>

<style scoped>
/* Acompanha a rolagem: quem acabou de salvar uma linha do fim da tabela está com o topo fora da tela */
.stale-list-alert {
  position: sticky;
  top: calc(var(--v-layout-top, 0px) + 8px);
  z-index: 2;
  background-color: rgb(var(--v-theme-surface));
}
</style>
