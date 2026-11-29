---
tags: [arquitetura, chat, protocolo]
---
# Chat — protocolo e regras do servidor

O servidor (`relay/`) é a **única fonte de verdade** das mensagens. O app desktop não guarda
mensagem nenhuma: lê páginas do servidor, envia pedidos e reage aos eventos que o servidor
espalha. A interface mostra só o que o servidor confirmou; o único estado transitório na página é
a mensagem "enviando" (identificada pelo `nonce`) até a confirmação chegar.

> [!note] Versão do protocolo
> Clientes a partir da 2.2.0 mandam `proto: 2` no `hello` e falam o protocolo abaixo. Clientes
> antigos (`msg`, `sync`, `stored`) continuam aceitos enquanto a atualização obrigatória não chega:
> o que eles enviam é gravado no formato novo e espalhado para os clientes novos.

## Conexão

- `{t:"away", on}`: o app avisa que o computador ficou sem uso (ou voltou). Com todos os aparelhos de uma
  pessoa sem uso e status `online`, os outros a veem como `idle`; status escolhido (`dnd`, `idle`,
  `invisible`) não muda. Servidor antigo ignora.
- `hello` ganha `proto: 2` e `device` (16 hex, aleatório por instalação, fixo).
- Mesmo `id` com o mesmo `device` substitui a sessão anterior (4409). Com `device` diferente, as
  duas sessões convivem (**vários dispositivos**): eventos de chat vão para todas; quadros `route`
  (chamadas, sinalização, perfil) vão só para a sessão mais recente. Presença: online enquanto
  houver uma sessão.
- `welcome` ganha `proto: 2`, `http` (token aleatório de 32 bytes em hex, vale enquanto a sessão
  existir, usado no cabeçalho `X-AV-Token` das rotas HTTP do servidor), `admin: {admin, active}` e
  `mutedUntil` (ms, 0 se não houver).
- Banido: o servidor manda `{t:"banned"}` e fecha com 4403. Expulso: `{t:"kicked", reason}` e fecha
  com 4410; o app espera 60 s para reconectar.
- Avisos do servidor à pessoa, em todas as suas sessões: `{t:"admin", admin, active}` quando ela
  entra como administradora ou liga/desliga o modo; `{t:"muted", until}` quando é silenciada
  (`until` em ms) ou deixa de ser (`until: 0`); `{t:"chat.wiped"}` quando um administrador apaga
  todas as mensagens.
- Os quadros `chat.*` só vão para sessões `proto: 2`; clientes antigos continuam recebendo o envelope
  `route` de sempre.

## Pedido e resposta

Todo pedido do cliente leva `r` (texto curto). A resposta é `{t:"res", r, ok:true, ...}` ou
`{t:"res", r, ok:false, error:"<texto em PT-BR para a tela>"}`.

| Pedido | Campos | Resposta | Evento espalhado |
|---|---|---|---|
| `chat.send` | `nonce`, `chat`, `text`, `replyTo?`, `attachments?` (ids) | `message` | `chat.new {message}` |
| `chat.edit` | `id`, `text` | `message` | `chat.update {message}` |
| `chat.delete` | `id` | — | `chat.delete {id, chat}` |
| `chat.react` | `id`, `emoji`, `on` | `message` | `chat.update {message}` |
| `chat.replaceFile` | `id`, `file` (anexo de texto atual), `with` (nova versão já enviada) | `message` | `chat.update {message}` |
| (recibos) | — | `chat.history` traz também `receipts: [{person, d, r}]` | `chat.receipts {chat, receipts}` quando alguém recebe (`d`) ou lê (`r`) |
| `chat.pin` | `id`, `on` | `message` (com `pinned`, `pinnedBy`) | `chat.update {message}` |
| `chat.pins` | `chat` | `messages` (fixadas, da mais recente para a mais antiga; até 50 por conversa) | — |
| `chat.history` | `chat`, `before?`/`after?`/`around?` (seq), `limit` (≤100) | `messages` (seq crescente), `chat` | — |
| `chat.read` | `chat`, `seq` | — | `chat.read {chat, seq}` às outras sessões da pessoa |
| `chat.typing` | `chat` | (sem resposta) | `chat.typing {chat, from, name}` aos outros membros |
| `chat.unread` | — | `chats: {chat: {count, mentions, lastSeq, readSeq}}` | — |
| `admin.login` | `password` | `admin` | — |
| `admin.mode` | `active` | `admin` | — |
| `admin.kick` / `admin.ban` / `admin.unban` | `id`, `reason?` | — | — |
| `admin.mute` | `id`, `minutes` (0 tira) | — | — |
| `admin.clear` | `chat` | `removed` | `chat.cleared {chat}` |
| `admin.bans` | — | `bans` | — |
| `admin.stats` | — | `messageBytes`, `messageCount`, `attachmentBytes`, `attachmentLimit` | — |
| `admin.wipe` | `confirm` (exatamente `"APAGAR TUDO"`) | `removed`, `attachments` | `chat.wiped` a todas as sessões |

`chat` do lado do cliente: `publico`, `g_…`, `c_…` (canal de um servidor) ou
`dm:<id da outra pessoa>`. O servidor guarda conversa privada como `dm:<menor>+<maior>` e devolve
sempre essa forma canônica; o app traduz. Os pedidos novos estão em [[#Servidores, canais e cargos]],
[[#Perfil, presença e mídia]], [[#Busca, encaminhar e prévia da lista]] e
[[#Denúncias, auditoria, painel e configurações]].

### Mensagem

```json
{"id":"…","seq":123,"chat":"publico","from":"<20 hex>","name":"Ana","ts":0,"edited":0,
 "text":"oi <@0123456789abcdef0123>","replyTo":"…","ref":{"id":"…","seq":120,"from":"…","name":"…","text":"…","attachments":0,"missing":false},
 "mentions":["…"],"reactions":[{"emoji":"👍","count":2,"users":["…"]}],
 "attachments":[{"id":"…","name":"foto.webp","type":"image/webp","size":1234,"width":800,"height":600,"expired":false}],
 "embeds":[{"url":"…","title":"…","description":"…","site":"…","color":"#…","image":true,"imageWidth":0,"imageHeight":0}],
 "nonce":"…"}
```

- `id` e `seq` são atribuídos pelo servidor; `seq` é global e crescente e serve de cursor.
- Hora (`ts`, `edited`) é a do servidor.
- `ref` resume a mensagem respondida: `seq` (para abrir o histórico com `around`), texto cortado em
  300 caracteres e `attachments` (quantos anexos ela tinha). Se ela foi apagada, vem só
  `{id, missing:true}`.
- Menção: `<@id>` no texto; o servidor extrai `mentions` (até 20) ao enviar e ao editar.
- Só o autor edita. O autor apaga a própria; administrador com o modo ativo apaga qualquer uma. Em
  canal, quem tem `MANAGE_MESSAGES` também apaga a dos outros (menos as do dono do servidor).
- Texto até 4.000 caracteres; vazio só com anexo. Até 20 emojis diferentes por mensagem.
- Silenciado não envia, não edita, não reage e não envia anexo.
- Limite de envio: 10 mensagens a cada 10 s por sessão (ajustável em `sendsPerTenSeconds`).
- `forwarded: true` aparece só nas mensagens encaminhadas.

### Recibos em conversas cheias

Com mais de 32 conexões na conversa (público ou canal grande), `chat.receipts` muda de ritmo, sem
mudar de formato: o "entregue" de uma mensagem vai só para as sessões do autor, e os "lidos" são
juntados por até 1 s num evento só. Em conversas menores tudo continua imediato e para todos. O
`chat.history` sempre traz os recibos completos.

## Servidores, canais e cargos

Um servidor ("space") é criado por qualquer pessoa (ou só por administradores, conforme
`spaceCreation`). Ids: servidor `s_<16 hex>`, canal `c_<16 hex>`, cargo `r_<8 hex>`. **O id do canal
é o id da conversa**: vale em todos os pedidos `chat.*`, recibos, anexos, `chat.unread`, `admin.clear`
e como `room` de chamada (canal de voz). Canal de voz também tem chat de texto.

Quem participa de um servidor participa de todos os canais dele. O servidor não aceita canal pela
prova de grupo (`groups`) nem pelo quadro antigo `msg`.

### Permissões (bits)

| Bit | Nome | Permite |
|---|---|---|
| 1 | `MANAGE_SPACE` | nome, descrição, imagens, permissões padrão, novo convite, registro |
| 2 | `MANAGE_CHANNELS` | criar, editar, apagar e reordenar canais |
| 4 | `MANAGE_ROLES` | cargos e quem os tem |
| 8 | `KICK` | expulsar |
| 16 | `BAN` | banir, desbanir, ver banidos |
| 32 | `MUTE` | silenciar no servidor |
| 64 | `MANAGE_MESSAGES` | apagar mensagem alheia, fixar, escrever em canal só de leitura |
| 128 | `SEND` | enviar mensagens |
| 256 | `CONNECT_VOICE` | entrar em chamada de canal de voz |
| 512 | `INVITE` | ver o convite |

Permissão de um membro = `defaultPermissions` + as dos cargos dele; o dono tem todas (1023). Padrão de
um servidor novo: `SEND | CONNECT_VOICE | INVITE` (896).

**Hierarquia.** `position` maior = cargo mais alto. A altura de alguém é a do maior cargo (0 sem
cargo; o dono está acima de todos). Só se age sobre membro **estritamente** abaixo e sobre cargo
**estritamente** abaixo da própria altura; ninguém dá nem tira permissão que não tem; ninguém age
sobre o dono. Quem não tem cargo não cria cargo.

**Limites:** 20 servidores por dono, 50 por pessoa, 50 canais, 20 cargos, 500 membros e 1.000 banidos
por servidor.

**Silêncio no servidor.** Sair, ser expulso ou banido não encerra um silêncio em andamento: quem volta
continua silenciado até o fim do prazo.

### Pedidos

| Pedido | Campos | Resposta | Exige |
|---|---|---|---|
| `space.list` | — | `spaces: [view]` | — |
| `space.create` | `name` (1–40), `description?` (≤300) | `space` | — |
| `space.update` | `space`, `name?`, `description?`, `defaultPermissions?` | `space` | `MANAGE_SPACE` |
| `space.media` | `space`, `kind` (`icon`/`banner`), `media` (id ou `""`) | `space` | `MANAGE_SPACE` |
| `space.delete` | `space`, `confirm` (nome exato) | — | dono ou administrador ativo |
| `space.invite` | `space` | `invite` | `INVITE` |
| `space.invite.reset` | `space` | `invite` | `MANAGE_SPACE` |
| `space.preview` | `invite` | `preview {id,name,description,icon,banner,memberCount,member}` | — |
| `space.join` | `invite` | `space` (repetir não faz mal) | não estar banido |
| `space.leave` | `space` | — | não ser o dono |
| `space.transfer` | `space`, `person` | — | dono |
| `space.members` | `space` | `members: [{id,name,nick,roles,joinedAt,mutedUntil,online}]` | membro |
| `space.kick` | `space`, `person`, `reason?` | — | `KICK` |
| `space.ban` | `space`, `person`, `reason?` (membro ou não) | — | `BAN` |
| `space.unban` | `space`, `person` | — | `BAN` |
| `space.mute` | `space`, `person`, `minutes` (0 tira; até 43.200) | — | `MUTE` |
| `space.bans` | `space` | `bans: [{id,name,reason,by,byName,at}]` | `BAN` |
| `space.audit` | `space`, `before?` (`at` da última recebida) | `entries` (100, da mais nova) | `MANAGE_SPACE` |
| `member.nick` | `space`, `person?` (padrão: a própria), `nick` (≤32; `""` limpa) | `space` | de outro: `MANAGE_ROLES` ou `KICK` |
| `member.roles` | `space`, `person`, `roles: [ids]` (a lista completa) | `space` | `MANAGE_ROLES` |
| `channel.create` | `space`, `name` (1–32), `type` (`text`/`voice`), `category?` (≤32), `topic?` (≤200), `readOnly?` | `space` | `MANAGE_CHANNELS` |
| `channel.update` | `space`, `channel`, `name?`, `category?`, `topic?`, `readOnly?` | `space` | `MANAGE_CHANNELS` |
| `channel.delete` | `space`, `channel` (nunca o último de texto) | `space` | `MANAGE_CHANNELS` |
| `channel.reorder` | `space`, `channels: [todos os ids, na nova ordem]` | `space` | `MANAGE_CHANNELS` |
| `role.create` | `space`, `name` (1–32), `color` (`#rrggbb`), `permissions` | `space` (o novo nasce embaixo) | `MANAGE_ROLES` |
| `role.update` | `space`, `role`, `name?`, `color?`, `permissions?` | `space` | `MANAGE_ROLES` |
| `role.delete` | `space`, `role` | `space` | `MANAGE_ROLES` |
| `role.reorder` | `space`, `roles: [todos os ids, **do mais alto ao mais baixo**]` | `space` | `MANAGE_ROLES` |

Apagar um servidor ou canal apaga as mensagens, os anexos e os recibos dele.

### View do servidor

```json
{"id":"s_…","name":"…","description":"","owner":"<20 hex>","icon":"","banner":"","createdAt":0,
 "defaultPermissions":896,
 "channels":[{"id":"c_…","name":"geral","type":"text","category":"","topic":"","readOnly":false,"position":0}],
 "roles":[{"id":"r_…","name":"Mod","color":"#aa00ff","permissions":64,"position":1}],
 "memberCount":1,
 "me":{"permissions":1023,"roles":[],"nick":"","mutedUntil":0}}
```

`channels` vem em ordem de `position` (0 primeiro); `roles`, do mais alto ao mais baixo. O convite
nunca faz parte da view.

### Eventos e presença

- `welcome.spaces: [view]`.
- `{t:"space.update", space: view}`: o servidor, os canais ou os cargos mudaram (todos os membros),
  ou algo do próprio `me` mudou (só a pessoa), ou a pessoa entrou (as sessões dela).
- `{t:"space.members", space:"s_…"}`: alguém entrou, saiu ou mudou; o app pede `space.members` de
  novo. Quando alguém entra ou sai, os demais recebem só este evento: o `memberCount` da view deles
  se atualiza pela lista.
- `{t:"space.remove", id, reason}` com `left`, `kicked`, `banned` ou `deleted`.
- Presença: `peer.spaces` traz os servidores em comum (a lista `peer.groups` continua só com
  `publico` e grupos `g_…`). Ao entrar, sair, ser expulso ou banido, o servidor reenvia `peer` entre a
  pessoa e os membros. Quando um servidor é apagado não há reenvio: o app tira o id dos `peers`.
- Quem entra num grupo (quadro `groups`) recebe, só naquela conexão, o `peer` de cada pessoa visível
  desse grupo, antes de os outros saberem da entrada; os demais continuam recebendo o `peer` de quem
  entrou. Quando um grupo ou servidor passa a ser comum aos dois, o app conta ao outro (`rooms`) as
  chamadas em que está.

### Chat e chamadas em canal

- Escrever (`chat.send`, `chat.edit` da própria, `chat.replaceFile` da própria, destino do
  `chat.forward`, `chat.typing`): ser membro, não estar silenciado no servidor, ter `SEND` e, em canal
  `readOnly`, `MANAGE_MESSAGES`.
- `chat.react`: ser membro e não estar silenciado. `chat.pin`: `MANAGE_MESSAGES` (administrador ativo
  também).
- `route` com `to` ou `f.room` = canal: o servidor só entrega entre membros; `call` com
  `joined:true` e `sig` exigem canal **de voz** e `CONNECT_VOICE` de quem envia; em `rooms` (até 128
  salas), as salas de canal que um dos lados não pode ver são retiradas. O que não passa é descartado
  em silêncio. O servidor não derruba uma ligação em andamento de quem perdeu o acesso: o app deve tirar a pessoa da
  sala quando receber `space.remove` ou `space.members`.

## Perfil, presença e mídia

`{id, name, bio, statusText, status, accent, avatar, banner, updatedAt, lastSeen, firstSeen}`.
`bio` ≤190, `statusText` ≤128, `status` = `online`, `idle`, `dnd` ou `invisible`, `accent` = `""` ou
`#rrggbb`, `avatar`/`banner` = id de mídia ou `""`. O perfil nasce no `hello`.

| Pedido | Campos | Resposta |
|---|---|---|
| `profile.set` | `bio?`, `statusText?`, `status?`, `accent?`, `avatar?`, `banner?` | `profile` |
| `profile.get` | `id` | `profile` |
| `profile.many` | `ids` (≤100) | `profiles` (só os que existem) |

- Nos perfis **dos outros**, `status` é `offline` tanto para quem saiu quanto para quem está
  invisível; só o próprio perfil mostra `invisible`. `lastSeen` não anda enquanto a pessoa está
  invisível.
- `{t:"profile.update", profile}` vai a todas as sessões (a própria recebe a sua visão). De quem está
  invisível, só as próprias sessões recebem.
- `welcome.profile` é o próprio perfil.
- Presença (`peer` de `welcome`, `online` e `peer`) ganha `status`, `statusText`, `accent`, `avatar`,
  `banner`, `profileAt` (= `updatedAt`) e `spaces`.
- **Invisível:** fora de `welcome.peers`, sem `online` nem `peer`; ao ficar invisível os outros
  recebem `offline`, ao voltar `online`. Não manda "digitando" nem "entregue", e os quadros
  automáticos `rtt`, `profile` e `profile?` dela são descartados. Ler uma conversa continua marcando
  como lida, e mensagens continuam chegando.

### Fotos e GIFs

- `POST /api/media`, corpo cru, `X-AV-Token`, `X-AV-Kind: avatar|banner|icon` → `201
  {id,type,size,width,height,animated}`. Só WebP e GIF (animados ou não), reconhecidos pela
  estrutura do arquivo, com até 1.500 quadros; no WebP animado, a imagem de cada quadro precisa ter o
  tamanho que o quadro declara. `avatar` e `icon`: até 1 MB e 512 × 512; `banner`: até 3 MB e
  1920 × 1080.
  Recusas: `400` tipo ou dimensão, `401` token, `413` grande demais, `415` formato, `429` mais de 20
  envios em 10 minutos, `507` espaço cheio.
- `GET /api/media/{id}` com `X-AV-Token` (qualquer pessoa conectada), `nosniff`. O conteúdo de um id
  nunca muda.
- A imagem é de quem enviou, do tipo declarado e usada **uma vez** (`profile.set` ou `space.media`);
  a substituída é apagada. A que ninguém usar some em 1 hora, e cada pessoa guarda no máximo 10 sem
  uso. Arquivos em `/data/media`; teto padrão de 1 GiB.

## Busca, encaminhar e prévia da lista

| Pedido | Campos | Resposta |
|---|---|---|
| `chat.search` | `q` (2–100), `chat?`, `from?`, `before?` (seq), `limit?` (≤50) | `messages` (mais nova primeiro), `next` |
| `chat.forward` | `id`, `chats` (1–5), `nonce` | `messages` (uma por destino, na ordem pedida) |

- A busca ignora maiúsculas e acentos, olha só o texto e só conversas que a pessoa lê. Examina no
  máximo 20.000 mensagens por pedido: `next` diferente de 0 é o `before` para continuar, mesmo com
  poucos ou nenhum resultado. Limite próprio: 10 seguidas, depois 1 a cada 2 s.
- Encaminhar exige ler a origem e escrever em todos os destinos (tudo ou nada). A cópia é de quem
  encaminha, com `forwarded: true`, sem resposta citada e sem notificar menções; os anexos não
  expirados ganham ids novos. Cada destino conta como um envio no limite. Repetir o mesmo `nonce` não
  duplica.
- `chat.unread`: cada conversa com mensagens ganha `last: {from, name, text (≤80), ts, attachments}`.

## Denúncias, auditoria, painel e configurações

| Pedido | Campos | Resposta |
|---|---|---|
| `report.create` | `message?`, `person?` (ao menos um), `reason` (3–500) | `id` |
| `admin.reports` | `status?` (`open`/`resolved`/`dismissed`), `offset?` | `reports` (50), `next` |
| `admin.report.resolve` | `id`, `status` (`resolved`/`dismissed`), `note?` | `report` |
| `admin.overview` | — | `online`, `sessions`, `people`, `spaces`, `messageCount`, `messageBytes`, `attachmentBytes`, `attachmentLimit`, `mediaBytes`, `mediaLimit`, `openReports`, `uptimeMs` (desde a subida do servidor), `memoryUsed`, `memoryMax` (heap) |
| `admin.people` | `q?` (nome ou começo do id), `offset?` | `people` (50): `{id,name,online,banned,mutedUntil,admin,firstSeen,lastSeen}`, `next` |
| `admin.spaces` | `offset?` | `spaces` (100): `{id,name,owner,ownerName,memberCount,channels,createdAt}`, `next` |
| `admin.space.delete` | `space`, `confirm` (nome exato) | — |
| `admin.audit` | `before?` (`at`) | `entries` (100) |
| `admin.settings.get` | — | `settings` |
| `admin.settings.set` | uma ou mais chaves | `settings` |

Todos os `admin.*` exigem o modo administrador ativo.

**Denúncia.** Só do que a pessoa consegue ler; guarda cópia do texto, da conversa e do autor, como
estavam. A mesma denúncia ainda aberta devolve o mesmo `id`. Limite: 5 a cada 10 minutos por pessoa
(20 por endereço); até 2.000 abertas. Cada denúncia: `{id,at,status,reason,reporter,reporterName,
person,personName,message?,chat?,text?,messageTs?,seq?,attachments?,note?,resolvedBy?,resolvedAt?}`.
Com `message` vem `seq`, a posição dela no histórico da conversa, para o painel saltar direto até ela.
Administradores ativos recebem `{t:"admin.report", report, openReports}` na criação e na resolução.

**Auditoria.** `{at,by,byName,action,target,targetName,detail,space}`; `action` é o nome do pedido
(`space.kick`, `channel.delete`, `chat.delete` de mensagem alheia, `chat.pin`, `chat.unpin`,
`admin.ban`, `admin.settings.set`…), `space` é `""` nas ações do servidor. Teto de 5.000 linhas e 500
por servidor; as ações do administrador do servidor são as últimas a sair.

**Configurações.**

| Chave | Valores | Padrão |
|---|---|---|
| `motd` | até 500 caracteres | `""` |
| `spaceCreation` | `anyone` ou `admins` | `anyone` |
| `maxUploadBytes` | 1 a 26.214.400 | 25 MiB |
| `attachmentLimitBytes` | ≥ 100 MiB | `ATTACHMENT_STORAGE_LIMIT_BYTES` ou 10 GiB |
| `mediaLimitBytes` | ≥ 50 MiB | `MEDIA_STORAGE_LIMIT_BYTES` ou 1 GiB |
| `sendsPerTenSeconds` | 1 a 60 | 10 |

`welcome.server` e o evento `{t:"server.settings", settings}` trazem só `motd`, `spaceCreation` e
`maxUploadBytes`. Baixar `attachmentLimitBytes` apaga os anexos mais antigos até caber.

## Limites de pedidos

Pedidos que gravam: 30 seguidos e 3 por segundo por pessoa. Leituras novas e pesadas (`chat.unread`,
`chat.pins`, `space.list`, `space.invite`, `space.preview`, `space.members`, `space.bans`,
`space.audit`, `profile.get`, `profile.many`): 60 seguidas e 10 por segundo. Passou:
"Muitas ações em pouco tempo. Espere alguns segundos e tente de novo." Uma conexão que deixa de ler
é derrubada sem quadro de fechamento (o app reconecta): com mais de 4 MB esperando envio, ou mais de
64 KB quando o total do servidor passa de 10 MB; acima de 16 MB no total, nenhum quadro maior que
64 KB entra na fila. A conta é em bytes.

Transferências HTTP (`/api/upload`, `/api/media`, `/api/files`, `/api/embed`) ocupam uma linha de
execução do servidor enquanto o outro lado envia ou lê: até 40 ao mesmo tempo, 24 por endereço.
Passou: `503` com "O servidor está ocupado com outras transferências. Tente de novo em instantes."

## Pré-visualização de links (Open Graph)

Depois de gravar (ou editar), o servidor busca até 3 links `http(s)` do texto — link entre `< >` não
gera prévia — e grava `embeds`, espalhando `chat.update`. A busca nunca atrasa o envio. Proteções:
só `http`/`https` nas portas 80 e 443, endereço resolvido e recusado se for loopback, privado,
link-local, CGNAT, multicast ou ULA, conferido de novo a cada redirecionamento (no máximo 3), 5 s de
limite, no máximo 1 MB de HTML lido, só `text/html`. Campos: `og:title`, `og:description`,
`og:image` (+ `width`/`height`), `og:site_name`, `theme-color`; sem `og:title`, usa `<title>` e
`meta description`. A imagem da prévia passa pelo servidor (`GET /api/embed/{mensagem}/{n}`), para
o site não ver o endereço de quem lê.

## Anexos

- Envio: `POST /api/upload` no servidor, corpo cru, `X-AV-Token`, `X-AV-Name` (nome codificado em
  URL), `Content-Type`. Até 25 MB por arquivo, até 10 por mensagem, até 20 esperando envio por
  pessoa. Devolve o anexo (`201`, o mesmo objeto de `attachments`); ele só vale depois de entrar numa
  mensagem (o que não entrar em 1 hora é apagado). Recusa: status HTTP com o texto em PT-BR no corpo
  (`413` grande demais, `415` formato recusado, `401` token inválido).
- O tipo gravado vem dos primeiros bytes do arquivo, não do que o app declara: WebP, GIF, WebM
  (`audio/webm` quando o app declara `audio/*`, senão `video/webm`), Ogg (`audio/ogg`), MP3
  (`audio/mpeg`), WAV (`audio/wav`), FLAC, MP4/M4A (`audio/mp4` quando declarado áudio, senão
  `video/mp4`) e PDF. Outro arquivo fica com o tipo declarado se for seguro, senão
  `application/octet-stream`. Mensagem de voz: `audio/webm` (Opus), nome "Mensagem de voz.webm".
- Imagem (G2): o app converte para WebP qualidade 0,85 com o lado maior em no máximo 2.560 px antes
  de enviar. O servidor recusa PNG/JPEG/BMP e WebP maior que 2.560 px; GIF fica original.
  Dimensões vêm do cabeçalho do arquivo, lidas no servidor.
- Leitura: `GET /api/files/{id}` com `X-AV-Token`, só para quem é da conversa. `nosniff`; o que não
  for imagem, vídeo ou áudio sai como `attachment`.
- Os arquivos ficam em `/data/attachments`, fora da conta de bytes das mensagens. Têm teto próprio de
  10 GiB (`ATTACHMENT_STORAGE_LIMIT_BYTES`): passou, os mais antigos são apagados até 90% do teto e a
  mensagem mostra o anexo com `expired: true` (espalhando `chat.update`).
- Cópia encaminhada é outro nome para os mesmos bytes (hard link, campo `content` no registro): conta
  uma vez no teto, e quando o conteúdo é o mais antigo ele sai de todas as mensagens que o mostram.

## Armazenamento

**Nenhuma mensagem é apagada automaticamente** — nem por idade, nem por tamanho. Mensagem só sai
quando o autor, um moderador do canal ou um administrador a apaga, quando um canal ou um servidor é
apagado, quando um administrador limpa uma conversa (`admin.clear`) ou apaga tudo (`admin.wipe`).

**O que se mede:** a soma, em bytes, das linhas de mensagem gravadas no SQLite — o JSON de cada
mensagem como está no banco: texto, autor, horários, menções, reações, metadados de prévia de link
e as referências aos anexos. Não entram os arquivos anexados, índices, páginas livres do SQLite e as
outras tabelas. Medição exata (`SUM(length(CAST(data AS BLOB)))`) ao iniciar e depois de cada
limpeza pedida por um administrador (`admin.clear`, `admin.wipe`); entre elas, inclusive ao apagar
canal ou servidor, o total anda pelo tamanho de cada linha gravada, editada ou apagada.
O número aparece em `admin.stats`.

## Administração

Senha em `ADMIN_PASSWORD` no servidor, nunca no app nem no repositório. Comparação em tempo
constante, no máximo 5 tentativas a cada 10 minutos por pessoa e por endereço. Quem acerta vira
administrador (guardado no servidor) e liga ou desliga o modo administrador; os poderes só valem com
o modo ligado. Banimento vale para a identidade e para o endereço de IP de onde ela conectou.
Administrador não expulsa, não silencia e não bane outro administrador. Banimento por endereço só
vale para endereço público (loopback e rede privada são compartilhados) e só quando a pessoa está
conectada no momento do banimento; offline, o banimento vale só para a identidade.

Servidores, canais e cargos não são apagados pelo `admin.wipe`, só as mensagens. Um administrador
com o modo ativo apaga um servidor inteiro com `admin.space.delete` (ou `space.delete`).

**Apagar tudo** (`admin.wipe`): exige o modo ativo e `confirm: "APAGAR TUDO"` exatamente. Apaga todas
as mensagens, os anexos delas (arquivo e registro) e o estado de leitura de todo mundo; anexos ainda
não enviados ficam. Roda uma vez por vez (um segundo pedido durante a limpeza é recusado), recalcula
os bytes, registra no log e espalha `{t:"chat.wiped"}` a todas as sessões `proto: 2`.

## Memória (contêiner de 186 MB)

As opções ficam no `relay/Dockerfile`. Num contêiner deste tamanho a JVM define o heap por
`MinRAMPercentage`, e não por `MaxRAMPercentage`: as duas ficam em 30% (56 MB de heap). O banco usa
4 conexões de leitura e 1 de escrita com 1 MiB de cache cada (`ANGATU_DB_POOL_SIZE`,
`ANGATU_DB_CACHE_KIB`), o Jetty para em 64 threads (`Main`) e `MALLOC_ARENA_MAX=2` contém as arenas
da biblioteca C no Linux.

Medido em 27/11/2026, no Windows, com `-XX:MaxRAM=186m` e essas opções, base com 200 mil mensagens e
carga sintética pesada por 90 s (500 conexões, 300 num mesmo servidor, 18 mensagens por segundo,
buscas, anexos de 8 MB, GIFs de até 3 MB, perfis, sinalização e reconexões):

| Medida | Opções anteriores | Atuais |
|---|---|---|
| Pico de working set | 259 MB | 176 MB |
| Pico de memória privada (commit) | 252 MB | 163 MB |
| Pico de working set privado | 239 MB | 155 MB |
| Heap vivo depois de GC completo | — | 28 MB |
| Threads | 297 | 110 |
| Parado, sem ninguém conectado | 103 MB | 99 MB |

A folga sobre 186 MB é de 31 MB no working set privado, a parte que o contêiner não consegue
recuperar. Falta repetir a medida dentro do contêiner Linux.

Repetido no mesmo dia, já com a AngatuLibraries `f7833f3` e os limites de fila e de transferência, com
uma carga do mesmo tipo (500 conexões, base com 200 mil mensagens, 90 s): pico de 173 MB de working
set, 157 MB de commit e 148 MB de working set privado, 65 threads, nenhuma conexão derrubada por
lentidão. Com 60, 400 e 480 conexões que param de ler e quadros de 120 KB em rajada, o servidor
anterior caía por falta de memória com 60; o atual continuou de pé nos três casos (com centenas delas,
conexões saudáveis também podem ser derrubadas e reconectam).
