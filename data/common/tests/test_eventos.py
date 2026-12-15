import json
from types import SimpleNamespace

import pytest

from vortex_common import eventos
from vortex_common.eventos import TOPICO, EventosError, comparar, conferir, ler_topico, main


def _evento(identificador, produto=21, tipo="SAIDA", quantidade=3):
    return {
        "movimentoId": identificador,
        "produtoId": produto,
        "tipoMovimentacao": tipo,
        "quantidadeMovimentada": quantidade,
    }


class ConsumidorFalso:
    """Three partitions; offsets start at 5, as after a retention."""

    BASE = 5
    AGORA = 1_000

    def __init__(self, *lista, erro_topico=None, erro_leitura=None, mudo=False):
        self.particoes = {0: [], 1: [], 2: []}
        self.momentos = {}
        for evento in lista:
            self.publicar(evento)
        self.erro_topico = erro_topico
        self.erro_leitura = erro_leitura
        self.mudo = mudo
        self.ao_atribuir = lambda: None
        self.fechado = False

    def publicar(self, evento, momento=AGORA):
        # Partition 2 stays empty
        self.particoes[evento["produtoId"] % 2].append(evento)
        self.momentos[id(evento)] = momento

    def list_topics(self, topico, timeout):
        return SimpleNamespace(
            topics={topico: SimpleNamespace(error=self.erro_topico, partitions=self.particoes)}
        )

    def get_watermark_offsets(self, tp, timeout):
        return self.BASE, self.BASE + len(self.particoes[tp.partition])

    def assign(self, particoes):
        self.ao_atribuir()
        self.posicao = {tp.partition: tp.offset for tp in particoes}

    def poll(self, timeout):
        if self.mudo:
            return None
        for particao, offset in self.posicao.items():
            if offset - self.BASE < len(self.particoes[particao]):
                self.posicao[particao] += 1
                evento = self.particoes[particao][offset - self.BASE]
                valor = json.dumps(evento).encode()
                momento = self.momentos[id(evento)]
                return SimpleNamespace(
                    error=lambda: self.erro_leitura,
                    partition=lambda p=particao: p,
                    offset=lambda o=offset: o,
                    value=lambda v=valor: v,
                    timestamp=lambda m=momento: (1, m),
                )
        raise AssertionError("read past the end")

    def close(self):
        self.fechado = True


def test_reads_every_partition_to_its_end():
    lidos, fins = ler_topico(ConsumidorFalso(_evento(1, 20), _evento(2, 21), _evento(3, 21)))
    assert sorted(e["movimentoId"] for e in lidos) == [1, 2, 3]
    assert fins == {0: 6, 1: 7, 2: 5}


def test_an_event_written_during_the_read_waits_for_the_next_pass():
    consumidor = ConsumidorFalso(_evento(1, 20), _evento(2, 21))
    consumidor.ao_atribuir = lambda: consumidor.publicar(_evento(3, 20))
    lidos, _ = ler_topico(consumidor)
    assert sorted(e["movimentoId"] for e in lidos) == [1, 2]


def test_an_empty_topic_has_no_events():
    assert ler_topico(ConsumidorFalso()) == ([], {0: 5, 1: 5, 2: 5})


@pytest.mark.parametrize(
    ("consumidor", "mensagem"),
    [
        (ConsumidorFalso(erro_topico="unknown topic"), "not available"),
        (ConsumidorFalso(_evento(1), mudo=True), "no message"),
        (ConsumidorFalso(_evento(1), erro_leitura="broker down"), "read failed"),
    ],
)
def test_a_topic_that_cannot_be_read_fails(consumidor, mensagem):
    with pytest.raises(EventosError, match=mensagem):
        ler_topico(consumidor)


def test_a_topic_without_partitions_fails():
    consumidor = ConsumidorFalso()
    consumidor.particoes = {}
    with pytest.raises(EventosError, match="not available"):
        ler_topico(consumidor)


def test_compare_names_each_kind_of_difference():
    movimentos = [_evento(1), _evento(2), _evento(3), _evento(4)]
    lidos = [_evento(1), _evento(2), _evento(2), _evento(3, quantidade=9), _evento(8), _evento(9, produto=1)]
    assert comparar(movimentos, lidos) == {
        "faltantes": [4],
        "repetidos": [2],
        "estranhos": [8],
        "divergentes": [3],
        "deOutrosProdutos": 1,
    }


def test_waits_for_the_last_event():
    consumidor = ConsumidorFalso(_evento(1))
    resumo = conferir(
        consumidor,
        [_evento(1), _evento(2)],
        0,
        relogio=lambda: 0,
        dormir=lambda segundos: consumidor.publicar(_evento(2)),
    )
    assert resumo == {
        "movimentos": 2,
        "eventosDeOutrosProdutos": 0,
        "offsetsFinais": {0: 5, 1: 7, 2: 5},
    }


def test_a_missing_event_fails_after_the_deadline():
    consumidor = ConsumidorFalso(_evento(1))
    movimentos = [_evento(1), _evento(2)]
    relogio = iter([0, 30, 60]).__next__
    with pytest.raises(EventosError, match="'faltantes': \\(1, \\[2\\]\\)"):
        conferir(consumidor, movimentos, 0, relogio=relogio, dormir=lambda segundos: None)


def test_a_repeated_event_fails():
    consumidor = ConsumidorFalso(_evento(1), _evento(1))
    movimentos = [_evento(1)]
    with pytest.raises(EventosError, match="repetidos"):
        conferir(consumidor, movimentos, 0)


def test_the_same_id_from_an_older_load_is_not_a_repetition():
    consumidor = ConsumidorFalso(_evento(1))
    consumidor.publicar(_evento(1), momento=999)
    assert conferir(consumidor, [_evento(1)], 1_000)["movimentos"] == 1


def test_an_event_of_an_older_load_does_not_stand_in_for_a_missing_one():
    consumidor = ConsumidorFalso()
    consumidor.publicar(_evento(1), momento=999)
    movimentos = [_evento(1)]
    relogio = iter([0, 60]).__next__
    with pytest.raises(EventosError, match="faltantes"):
        conferir(consumidor, movimentos, 1_000, relogio=relogio)


def test_main_reads_the_export_and_closes_the_consumer(tmp_path, monkeypatch):
    destino = tmp_path / "movimentos.json"
    destino.write_text(
        json.dumps({"cargaId": 1, "abertaEmMs": 1_000, "movimentos": [_evento(1)]}), encoding="utf-8"
    )
    consumidor = ConsumidorFalso(_evento(1))
    configuracoes = []
    monkeypatch.setattr(eventos, "Consumer", lambda config: configuracoes.append(config) or consumidor)
    ambiente = {"RETAIL_EXPORT_PATH": str(destino), "KAFKA_BOOTSTRAP_SERVERS": "kafka:19092"}
    assert main(ambiente) == 0
    assert consumidor.fechado
    assert configuracoes[0]["bootstrap.servers"] == "kafka:19092"
    assert configuracoes[0]["enable.auto.commit"] is False


def test_topic_is_the_one_of_the_application():
    assert TOPICO == "vortex.movimento.estoque"
