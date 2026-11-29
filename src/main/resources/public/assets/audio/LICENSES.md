---
tags: [angatu-voice, audio]
---
# Sons do Angatu Voice

Todos os sons de `assets/audio/` foram produzidos em 27/11/2026 no **Mirli** (<https://github.com/HamSanders/soundbox>, versão 0.6.2), com o modelo **ACE-Step 1.5 Turbo** (`audiocpp-ace-step`, licença **MIT**, uso comercial liberado), todos instrumentais (`lyrics: [instrumental]`), e conferidos no **audio-analyzer**. MP3 mono, 48 kHz (LAME VBR `-q:a 3`).

Como o ACE-Step é um modelo de música, cada arquivo foi montado a partir de notas recortadas das tomadas da tabela do fim: recorte no ataque, transposição de no máximo 10 semitons pela velocidade de reprodução, filtro que mantém a nota, envelope e fades, montagem em sequência, passa-alta e passa-baixa, nivelamento e codificação com FFmpeg. Nenhum som foi gerado por oscilador, ruído ou onda escrita em código. Os tons de telefone padrão são uma nota de ocarina afinada em 425 Hz e cortada na cadência da [Resolução CD/ANATEL nº 473/2007](https://www.legisweb.com.br/legislacao/?id=106413).

A música de chamada (`assets/ringtone.mp3`) é outro arquivo, escolhido pelo dono do projeto.

## As regras

- **Direção:** subir é ligar, entrar ou começar. Descer é desligar, sair ou terminar. Todo par usa as mesmas notas em ordem inversa (`peer-muted` e `peer-unmuted`: o mesmo toque, grave e agudo).
- **Timbre:** diz de quem é o assunto. Microfone e fone em marimba; silenciar alguém em bloco de madeira; sua chamada e canal de voz em harpa; outras pessoas em kalimba; transmissão e espectador em harpa; avisos em celesta; conversa direta em vidro; erro em marimba; telefone em 425 Hz.
- **Nível:** altos por decisão do dono (29/11/2026), no mesmo patamar da música de chamada: depois do nivelamento, todos receberam +11 dB com limitador, com pico real máximo de -1 dBTP para não distorcer. O volume padrão no app é 100%, ajustável por aviso. Comando: `ffmpeg -af "volume=11dB,alimiter=limit=0.891:level=disabled:latency=1" -ac 1 -ar 48000 -c:a libmp3lame -q:a 3`.
- **Silêncio:** ensurdecido, você não ouve os avisos sobre outras pessoas nem as mensagens. Seus próprios controles continuam soando.
- **Laços:** o tom de chamada e a chamada em espera têm o período exato (5 s no padrão; 4 s nas alternativas de tom de chamada) e terminam em silêncio.

Cada aviso pode ser trocado nas configurações (aba Sons) por outro som desta pasta, por um arquivo do próprio usuário ou desligado.

## Padrão

| Arquivo | Evento | Tomadas (semente) | Licença |
|---|---|---|---|
| `interface/mute.mp3` | Você desliga o microfone. Marimba, duas notas descendo (D5 A4). | T01 (1101) | MIT |
| `interface/unmute.mp3` | Você liga o microfone. Espelho: subindo (A4 D5). | T01 (1101) | MIT |
| `interface/deafen.mp3` | Você desliga o fone. Marimba mais grave, três notas descendo (A4 D4 A3). | T01 (1101) | MIT |
| `interface/undeafen.mp3` | Você liga o fone. Espelho: três notas subindo. | T01 (1101) | MIT |
| `interface/peer-muted.mp3` | Você silencia alguém, ou todos. Um toque curto, grave. | T10 (7101) | MIT |
| `interface/peer-unmuted.mp3` | Você volta a ouvir alguém, ou todos. O mesmo toque, agudo. | T10 (7101) | MIT |
| `interface/error.mp3` | Algo deu errado. Duas batidas graves de marimba em trítono. | T01 (1101) | MIT |
| `calls/call-joined.mp3` | Você entra numa chamada em que já há gente. Arpejo maior de três notas, subindo. | T07 (6101) | MIT |
| `calls/call-ended.mp3` | A sua chamada termina. Espelho: o arpejo descendo. | T07 (6101) | MIT |
| `calls/call-busy.mp3` | Recusaram a sua chamada. 425 Hz, 250 ms ligado e 250 ms desligado, três vezes. | T12 (8101) | MIT |
| `calls/call-ringback.mp3` | Você espera ser atendido. 425 Hz, 1 s ligado e 4 s desligado; período 5,000 s. | T12 (8101) | MIT |
| `calls/call-waiting.mp3` | Outra chamada durante a conversa. Dois bipes baixos; período 5,000 s. | T12 (8101) | MIT |
| `calls/peer-joined.mp3` | Outra pessoa entra na sua chamada ou canal. Kalimba, duas notas subindo. | T02 (2101) | MIT |
| `calls/peer-left.mp3` | Outra pessoa sai da sua chamada ou canal. Espelho: descendo. | T02 (2101) | MIT |
| `calls/voice-joined.mp3` | Você entra num canal de voz. Duas notas, quinta subindo. | T07 (6101) | MIT |
| `calls/voice-left.mp3` | Você sai de um canal de voz. Espelho: quinta descendo. | T07 (6101) | MIT |
| `notifications/message-received.mp3` | Mensagem fora da conversa aberta. Duas notas suaves, subindo. | T09 (4101) | MIT |
| `notifications/mention.mp3` | Menção a você. Nota repetida e salto para cima. | T09 (4101) | MIT |
| `notifications/direct-message.mp3` | Mensagem em conversa direta. Duas notas rápidas e uma resposta. | T08 (4202) | MIT |
| `notifications/call-missed.mp3` | Chamada perdida. Três notas, descendo devagar. | T09 (4101) | MIT |
| `notifications/network-connected.mp3` | A conexão com o servidor volta. Três notas subindo até a oitava. | T09 (4101) | MIT |
| `notifications/stream-started.mp3` | Começa uma transmissão de tela. Três pares de quintas, subindo. | T07 (6101) | MIT |
| `notifications/stream-stopped.mp3` | Termina uma transmissão de tela. Espelho: quintas descendo. | T07 (6101) | MIT |
| `notifications/viewer-joined.mp3` | Alguém começa a assistir à sua tela. Duas notas curtas, subindo. | T07 (6101) | MIT |
| `notifications/viewer-left.mp3` | Alguém para de assistir à sua tela. Espelho: descendo. | T07 (6101) | MIT |

## Alternativas

| Arquivo | Evento | Tomadas (semente) | Licença |
|---|---|---|---|
| `alternatives/calls/call-ringback-celesta.mp3` | Tom de chamada (laço), em celesta. | T09 (4101) | MIT |
| `alternatives/calls/call-ringback-harp.mp3` | Tom de chamada (laço), em harpa. | T07 (6101) | MIT |
| `alternatives/calls/call-ringback-marimba.mp3` | Tom de chamada (laço), em marimba. | T01 (1101) | MIT |
| `alternatives/calls/call-waiting-celesta.mp3` | Chamada em espera (laço), em celesta. | T09 (4101) | MIT |
| `alternatives/calls/call-waiting-marimba.mp3` | Chamada em espera (laço), em marimba. | T01 (1101) | MIT |
| `alternatives/calls/join-celesta.mp3` | Entrar (chamada, canal ou pessoa), em celesta. | T09 (4101) | MIT |
| `alternatives/calls/join-glass.mp3` | Entrar (chamada, canal ou pessoa), em vidro. | T08 (4202) | MIT |
| `alternatives/calls/join-marimba.mp3` | Entrar (chamada, canal ou pessoa), em marimba. | T01 (1101) | MIT |
| `alternatives/calls/leave-celesta.mp3` | Sair (chamada, canal ou pessoa), em celesta. | T09 (4101) | MIT |
| `alternatives/calls/leave-glass.mp3` | Sair (chamada, canal ou pessoa), em vidro. | T08 (4202) | MIT |
| `alternatives/calls/leave-marimba.mp3` | Sair (chamada, canal ou pessoa), em marimba. | T01 (1101) | MIT |
| `alternatives/interface/error-harp.mp3` | Erro, em harpa. | T07 (6101) | MIT |
| `alternatives/interface/error-marimba.mp3` | Erro, em marimba. | T01 (1101) | MIT |
| `alternatives/interface/error-woodblock.mp3` | Erro, em bloco de madeira. | T10 (7101) | MIT |
| `alternatives/notifications/call-missed-harp.mp3` | Chamada perdida, em harpa. | T07 (6101) | MIT |
| `alternatives/notifications/call-missed-marimba.mp3` | Chamada perdida, em marimba. | T01 (1101) | MIT |
| `alternatives/notifications/direct-message-celesta.mp3` | Conversa direta, em celesta. | T09 (4101) | MIT |
| `alternatives/notifications/direct-message-harp.mp3` | Conversa direta, em harpa. | T07 (6101) | MIT |
| `alternatives/notifications/direct-message-kalimba.mp3` | Conversa direta, em kalimba. | T02 (2101) | MIT |
| `alternatives/notifications/mention-glass.mp3` | Menção, em vidro. | T08 (4202) | MIT |
| `alternatives/notifications/mention-harp.mp3` | Menção, em harpa. | T07 (6101) | MIT |
| `alternatives/notifications/mention-marimba.mp3` | Menção, em marimba. | T01 (1101) | MIT |
| `alternatives/notifications/message-received-glass.mp3` | Mensagem, em vidro. | T08 (4202) | MIT |
| `alternatives/notifications/message-received-harp.mp3` | Mensagem, em harpa. | T07 (6101) | MIT |
| `alternatives/notifications/message-received-marimba.mp3` | Mensagem, em marimba. | T01 (1101) | MIT |
| `alternatives/notifications/network-connected-harp.mp3` | Conectado, em harpa. | T07 (6101) | MIT |
| `alternatives/notifications/network-connected-marimba.mp3` | Conectado, em marimba. | T01 (1101) | MIT |
| `alternatives/notifications/stream-started-kalimba.mp3` | Transmissão iniciada, em kalimba. | T02 (2101) | MIT |
| `alternatives/notifications/stream-started-marimba.mp3` | Transmissão iniciada, em marimba. | T01 (1101) | MIT |
| `alternatives/notifications/stream-stopped-kalimba.mp3` | Transmissão encerrada, em kalimba. | T02 (2101) | MIT |
| `alternatives/notifications/stream-stopped-marimba.mp3` | Transmissão encerrada, em marimba. | T01 (1101) | MIT |

## Tomadas

| Tomada | Id no Mirli | Semente | Prompt |
|---|---|---|---|
| T01 | `82d86679-90df-41e1-ae45-c019c535f525` | 1101 | solo marimba, soft rubber mallet, single separate notes played one at a time with a long pause between each note, slow, sparse, dry close microphone, quiet room, clean studio sample, no drums, no accompaniment |
| T02 | `63a2f717-28cb-45ac-baf9-24965edd1c65` | 2101 | solo kalimba thumb piano, gentle single separate plucked notes played one at a time, a long silent pause between notes, very slow and sparse, dry close microphone, clean studio sample, no drums, no bass, no accompaniment |
| T07 | `459d6603-4395-4538-a9e3-280fa40a9e1a` | 6101 | solo concert harp, single separate plucked strings played one at a time, long silent pause between notes, very slow and sparse, warm soft touch, dry close recording, no drums, no accompaniment |
| T08 | `bd2b9a52-0403-4e3d-b6af-510523363101` | 4202 | solo crystal glass marimba, soft gentle glassy chime notes played one at a time with long pauses, very slow and sparse, smooth rounded tone, dry close recording, no drums, no accompaniment |
| T09 | `4dcf12c1-61e4-40e8-843a-563ce101d7fd` | 4101 | solo celesta, delicate soft single separate notes played one at a time, long silent pause between notes, very slow and sparse, warm gentle bell tone, dry close recording, no drums, no accompaniment |
| T10 | `5f5bb8a5-ffb3-498c-ad11-8d93b09ac6a9` | 7101 | solo wooden percussion, soft single taps on small wood blocks, one tap at a time with a silent pause between taps, slow and sparse, dry close microphone, natural wood sound, no melody, no drums kit, no accompaniment |
| T12 | `0d0f61ce-31ae-4615-bb03-7b552dadc799` | 8101 | solo ocarina, long soft sustained single note held steady on one pitch A4, no vibrato, pure round tone, then silence, then the same long note again, dry close recording, no accompaniment, no drums |
