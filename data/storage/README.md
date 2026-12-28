# Storage v4 — consultas nativas, índices y transacciones (revisión P0-A)

## Qué cambia frente al Storage 17 original

Se mantienen los siete motores, el contrato neutral de documento, codecs y revisiones CAS. Los
motores MongoDB y JDBC (MariaDB, MySQL, PostgreSQL, SQLite) implementan ahora un **planificador
nativo de predicados escalares** y **count/página/orden en el motor**, sin descargar todos los
payloads para cada búsqueda. El payload neutral sigue siendo la fuente de verdad; una proyección
escalar materializada y versionada traduce tipos sin coerción SQL/BSON. No se fuerza root reactor,
SDK Minecraft, driver ajeno, broker ni native access al consumidor que no los usa.

SQL almacena una tabla de proyección por colección con PK(id_hash,field_hash) e índices por
field_hash,rank,sort_key e igualdad de texto normalizado. Escribe payload y proyección dentro de
la misma transacción de revisión: inserta campos al crear, actualiza **solo las proyecciones
cambiadas**, elimina al borrar. Mongo guarda proyección en el mismo documento y crea índices
compuestos por campo/ID, con collation simple; CAS reemplaza documento + proyección juntos.
Orden de String usa comparación UTF-16 de Java (clave binaria / hex), BigDecimal usa representación
ordenable exacta por signo/exponente/dígitos (sin double, sin pérdida para importes financieros).
Missing, null, boolean, number y string conservan el orden del motor de referencia.
La comparación textual literal sensible/insensible usa normalización Locale.ROOT explícita;
no admite regex arbitrario. Contains/starts/ends no garantizan uso de índice de prefijo para
todas las consultas, pero su filtro se ejecuta sobre proyección en el motor, sin extraer JSON.

## Declaración de índices

Con codec manual:

```java
var ID = StorageField.id(Codecs.STRING);
var AMOUNT = StorageField.required("amount", Codecs.DECIMAL).indexed();
var EMAIL = StorageField.required("email", Codecs.STRING).secondary();
var DESCRIPTION = StorageField.required("description", Codecs.STRING).unindexed();
var CODE = StorageField.required("code", Codecs.STRING).indexed();
```

Con APT/reflexión:
```java
@StorageKey(indexed=true) private BigDecimal amount;
@StorageExtraIdentifier private String email;
@StorageKey(unindexed=true) private String description;
```

Los identificadores primarios y codecs bounded int, long, boolean, UUID se indexan de forma
automática; los secundarios String se indexan de forma automática. Otros campos escalares son
opt-in mediante indexed()/@StorageKey(indexed=true). unindexed() desactiva un índice automático
distinto del ID. @StorageKey(indexed=true,unindexed=true) es inválida. Máximo 32 campos
escalar indexados (incluido ID) para acotar índice y write amplification en Mongo; los valores
indexados tienen máximo 512 bytes por clave binaria y texto normalizado (aprox. 256 unidades
UTF-16 para String). Missing/null soportados. Índices ordenados requieren valores escalares,
no mapas/arrays. Campo grande o documento complejo: mantenerlo unindexed. El límite
se verifica antes de escribir en JDBC/Mongo, **no se truncan** valores para simular igualdad.
Los límites de payload/colección del driver siguen vigentes. No cambiar tipo/schema en
producción sin versionado explícito.

## Selección del plan y operaciones

```java
var filter = StoragePredicate.and(
    AMOUNT.gte(new BigDecimal("10.01")),
    EMAIL.startsWith("ana", StoragePredicate.Case.INSENSITIVE)
);
var query = StorageQuery.where(filter).orderBy(AMOUNT, StorageQuery.Direction.DESC).page(50, 0).nativeOnly();
System.out.println(repository.queryPlan(query)); // NATIVE en SQL/Mongo con índices adecuados.
var page = repository.query(query);
long exactCount = repository.count(filter, QueryMode.REQUIRE_NATIVE);
```

QueryPlan indica DIRECT_IDENTITIES (find de conjunto finito por primary ID: igualdad, IN,
AND/intersección y OR si todas las ramas tienen límite), NATIVE (todo en driver),
NATIVE_CANDIDATES (predicado necesario al servidor y filtro/orden residual en Java en presupuesto
acotado) o BOUNDED_SCAN (evaluador de referencia). nativeOnly()/REQUIRE_NATIVE falla explícitamente
si no hay plan completamente nativo/directo; consultar queryPlan no ejecuta una query.
El modo compatible ALLOW_BOUNDED_SCAN mantiene la API existente y aplica los límites previos.
Paths anidados y array contains aún usan residual/referencia salvo dominio de IDs acotado.
Valkey mantiene lectura hash/CAS, count total nativo y nuevo fast path ID; no simula índices
secundarios de búsqueda. YAML/Memory son motores de referencia, no motores remotos nativos.

IDs de un solo tipo pueden continuarse por keyset ascendente con
StorageQuery.all().page(50,0).afterId(ID,lastId).nativeOnly(), evitando sucesivos offsets.
Orden personalizado conserva tie-break por ID y offset; no promete snapshot entre páginas.
No se promete keyset compuesto sin una API de cursores compuestos.

lookupSecondary(field, value, limit, offset, mode) y lookupAlias(field, value, limit, offset, mode)
del repositorio exponen referencias **con su revisión**, alias String con case folding literal.
No implementan unicidad ni una tabla de aliases externos independientes del modelo actual.
Si varias filas coinciden se devuelven todas/paginadas; un consumidor que requiera unicidad
debe validar ese contrato y no elegir la primera. Unicidad declarativa y tablas de referencias
legacy quedan como capacidad futura (no falsear paridad).

StoragePath.of("profile","stats","wins").compare(...), StoragePath.dotted("profile.stats.wins")
y builder de StorageMutation aceptan rutas anidadas explícitas de objetos: compare/exists/IN,
contains array, text literal, set/unset/increment. No interpolan paths directamente como SQL/BSON.
No atraviesan arrays ni mutan identidad. Valida el documento completo antes de CAS.
Set puede crear objetos intermedios faltantes; no sobrescribe intermedios no-objeto.
Increment requiere número existente, y todos los cambios se aplican atómicamente o ninguno.

## Aplicación: transacciones reales

JDBC y Mongo en modo TRANSACTIONAL (replica set/sharded con operación transaccional compatible)
exponen DocumentStore.supportsTransactions()/inTransaction y StorageRepository.inTransaction
/ inTransactionAsync, para **varios documentos dentro de una colección**. Usar solo la vista
entregada al callback síncrono y misma ejecución/hilo; no retenerla, no compartirla con otro hilo,
no usar el repositorio padre durante la transacción, no retornar futures que dependan de ella.
El motor invalida la vista escapada, realiza commit al retorno exitoso y rollback ante excepción.
JDBC usa aislamiento provisto por la DB/conexión, no garantiza SERIALIZABLE por defecto.
No se reejecuta el callback de aplicación automáticamente; tratar conflicto/deadlock según política
de aplicación y no duplicar efectos externos. Un timeout/cancelación tras commit puede ser ambiguo.
StorageException.Code.COMMIT_UNKNOWN exige reconciliar antes de reintentar un incremento.
No es transacción distribuida entre DBs/colecciones ni exactly-once sobre servicios externos.

```java
repository.inTransaction(tx -> {
    var from = tx.find(fromId).orElseThrow();
    var debit = tx.mutate(fromId, StorageMutation.builder()
        .expectRevision(from.revision())
        .when(AMOUNT.gte(amount))
        .increment(AMOUNT, amount.negate()).build());
    if (!debit.applied()) throw new IllegalStateException("Fondos no disponibles");
    var credit = tx.mutate(toId, StorageMutation.builder().increment(AMOUNT, amount).build());
    if (!credit.applied()) throw new IllegalStateException("Destino inexistente");
    return null;
});
```

Mongo standalone, Valkey, Memory y YAML no ofrecen esta capability (ni transacción emulada).
JdbcTransactions.run(DataSource, callback) restaura un escape hatch sobre una sola Connection
para tablas relacionales propias de la aplicación, incluidas múltiples tablas; no escribir
directamente tablas internas de Meteor porque se romperían proyección/revisión/metadata.
Para consumidores con múltiples colecciones Meteor, falta una unidad de trabajo multi-colección
bound a la misma sesión/connection; no asumir que el escape hatch conserva sus invariantes.

## Compatibilidad de datos / mantenimiento offline

La proyección usa fingerprint versionado de la selección de campos. Conserva los payloads y
revisiones v4 anteriores; **no se modifica una base v3 automáticamente**. Abrir colección no
vacía con formato incompatible o campos de índice cambiados devuelve UNSUPPORTED si no se
solicita una actualización explícita. Los constructores open/connect de cada motor JDBC y Mongo
aceptan un último parámetro ProjectionUpgrade.REBUILD_OFFLINE:

1. Obtener backup verificable y parar **todos** los escritores, incluso procesos anteriores.
2. Reabrir con el mismo schema/versión de datos y configuración de índices actual, REBUILD_OFFLINE.
   JDBC crea/reconstruye proyección en transaction con metadata writer lock y paginado interno;
   Mongo reconstruye q por documento con CAS de revisión, marca rebuilding y solo publica
   fingerprint al completar. Si se interrumpe Mongo, repetir offline tras revisar.
3. Comprobar counts/queries/IDs/revisiones y reabrir normalmente REQUIRE_CURRENT.
4. No mezclar lectores/escritores de binarios antiguos: el formato anterior desconoce las
   proyecciones y un proceso antiguo puede dejarlas obsoletas aunque el conteo de filas sea igual.
   Si vuelve temporalmente al binario anterior, reconstruir offline antes de volver al nuevo.
   No usar esta operación para cambiar schema físico de v3, para el cual se requiere migración
   de datos y alias con el migrador legacy o extractores específicos.

## Pruebas y límites

Las suites de SQLite/Mongo prueban equivalencia vs MemoryDocumentStore para decimal exacto,
missing/null, literal Unicode, comparación, booleanos, multi-columna orden/página, cambios/borrado,
rebuild preservando dato/revisión, conflicto y modo nativeOnly. Tests SQL/Mongo transaccionales
prueban commit y rollback multi-documento dentro de una colección, vista escapada y límites.
Suite opcional SQLite con -Dmeteor.storage.largeFixture=true carga ~70 MB de datos válidos
(>64 MiB límite scan histórico): count/select nativo y residual selectivo deben pasar mientras
el scan completo de campo no indexado falla de forma explícita. No son números de TPS/latencia
de producción. Debe mantenerse alerta de degradación ante query plan BOUNDED_SCAN, presupuesto
de pool y revisión global serializada. Faltaban en fase 21 índices documentales Valkey, índices únicos/aliases
externos, optimización nativa de nested/array y medición de p95/p99 en datasets reales.

### SQLite: ordenación selectiva sin recorrer el índice de orden completo

SQLite 3.42 (driver fijado por el proyecto) podía elegir el primer índice de ORDER BY como
loop exterior, recorriendo numerosas claves de orden aun cuando un filtro escalar de igualdad
seleccionaba muy pocas filas. El plan adaptativo prueba solo hasta un presupuesto de candidatos
acotado (256–4096, según página/offset) sobre la igualdad positiva indexada. Para conjunto pequeño
hace CROSS JOIN desde esa proyección, después PK documento/proyección de orden, y ordena los
candidatos; para conjunto amplio conserva el plan anterior del optimizador. También admite una
igualdad directa como ancla de AND conservando las otras condiciones como residuales. La prueba
de cardinalidad elige estrategia, no resultados; ranking de missing/null y las claves escalares
exactas y desempate de ID siguen iguales. Se limita a SQLite; no fuerza orden del optimizador
en MariaDB/MySQL/PostgreSQL.

Fixture de 10.000 documentos en SQLite in-memory (35 muestras, 8 calentamientos, mismo código
de cliente y datos, 10 coincidencias): p50 página 2,231 ms antes del ancla y 0,548 ms después,
p95 3,333 a 0,931 ms. Count no se modificó (0,109 frente a 0,098 ms). Un EXPLAIN QUERY PLAN
en el driver fijado confirmó que en una proyección de 100.000 documentos el índice que antes
recorría solo field_hash del campo de orden pasó a usar los tres criterios field_hash,rank,sort_key
del filtro de igualdad. El microprobe de esa sentencia, no latencia completa del repositorio,
dio p50 8,259 a 0,613 ms. Resultados locales indicativos, no SLA. El coste de mantener proyecciones
en insert sigue siendo mayor que el almacenamiento anterior sin índices; declarar únicamente
índices útiles y usar unindexed() donde corresponda. Mantener pruebas de dataset y selectividad
representativas antes de generalizar medidas.

## Capacidades avanzadas de Storage

### Transacciones y escritura masiva

`RemoteDocumentStore.supportsGroupTransaction(List.of(a,b))` comprueba que los almacenes
pertenecen al mismo recurso transaccional: JDBC exige la misma instancia de `DataSource`
y dialecto; Mongo exige el mismo cliente y modo TRANSACTIONAL. No hay transacción
distribuida entre motores ni entre clientes independientes. Para dos a 32 colecciones:

```java
var result = RemoteDocumentStore.groupTransaction(List.of(accounts, ledger), group -> {
    var accountTx = group.typed(accounts, accountCodec);
    var ledgerTx = group.typed(ledger, ledgerCodec);
    // Mutar datos usando exclusivamente las vistas de la transacción.
    return null;
});
```

Las vistas quedan invalidadas al finalizar el callback; una excepción aborta la transacción.
No llamar los almacenes originales desde el callback. Mongo no reejecuta el callback del
usuario automáticamente. Un fallo de confirmación incierto no debe tratarse como rollback.

`DocumentStore.supportsAtomicBatch()` y `batch(StorageBatch)` ofrecen inserciones,
reemplazos y borrados atómicos en una colección, hasta 128 IDs distintos y 16 MiB de
payload nuevo. Reemplazos y borrados reciben revisión esperada; un conflicto indica
el índice de la operación conflictiva y no publica ninguna escritura. JDBC usa lotes SQL
para documentos/proyecciones/aliases, Mongo transaccional usa bulkWrite, memoria/YAML
publican un único estado. Una violación única devuelve CONSTRAINT y aborta el lote.
Mongo standalone y Valkey no anuncian esta garantía (no hay rollback transaccional del
motor para el lote completo).

### Identificadores secundarios únicos y referencias

```java
var email = StorageField.nullable("email", Codecs.STRING).unique();
var aliases = StorageField.required("aliases", Codecs.list(Codecs.STRING)).uniqueAlias();
var owner = store.lookupUnique(aliases, DataValue.string("nickname"));
var ref = StorageReference.snapshot(store.schema(), owner.orElseThrow());
var sameRevision = store.resolve(ref);
```

EXACT impone unicidad de scalar de tipo exacto; ALIAS normaliza texto o lista de textos con
Locale.ROOT (sin normalizar acentos ni espacio). Null/missing no reservan clave; aliases
repetidos dentro de un documento se coalescen; 128 aliases por documento, 512 bytes por
clave canónica. La restricción es por colección/campo, no global. JDBC usa tabla con PK
compuesta, Mongo índice único sparse multikey y Valkey un mapa verificado en el CAS Lua.
Las referencias son colección+ID con revisión opcional, no cascadas ni claves foráneas
entre colecciones. `StorageReference.to` resuelve también versiones posteriores.

### Keyset compuesto y proyecciones anidadas

`StoragePage.nextCursor()` ofrece un cursor por posiciones escalares en el orden solicitado
con desempate estable por ID. Reusar `query.after(cursor)` sobre la misma consulta conserva
el filtro, reinicia offset y comprueba colección, versión y orden. Missing y null se distinguen;
las páginas sucesivas no garantizan un snapshot continuo bajo escrituras concurrentes.

```java
var profile = StorageField.required("profile", Codecs.OBJECT).indexPath("address", "city");
var tags = StorageField.required("tags", Codecs.list(Codecs.STRING)).indexElements();
var city = StoragePath.of("profile", "address", "city");
var predicate = StoragePredicate.and(city.eq(DataValue.string("Quito")),
    StoragePredicate.contains(tags, "meteor"));
```

SQL/Mongo ejecutan predicados escalares sobre paths declarados y membership de elementos
escalares sin cargar todos los documentos. Los segmentos se interpretan literalmente
(incluye puntos dentro de un segmento); arrays no se recorren por posición. Las proyecciones
de arrays tienen presupuesto de 128 elementos y claves de hasta 512 bytes. Elementos
compuestos, paths no declarados y otras operaciones no soportadas usan evaluación portable
acotada o fallan en REQUIRE_NATIVE; nunca se presentan como nativas. Índices de paths
exigen hojas escalares compatibles y no implican ordenación por paths.

### Planes Valkey y actualizaciones físicas

Valkey dispone de índices exactos lexicográficos (ZSET puntuación cero) para comparaciones
escalares, null/missing, texto igual/prefijo, paths declarados y membership escalar. Count
de rango soportado usa ZLEXCOUNT; página con candidato selectivo utiliza NATIVE_CANDIDATES
y sigue evaluando/ordenando en Java. Candidatos se capturan en un script Lua con máximo
2.048 filas y presupuesto de 64 MiB; sobrepasar el presupuesto no devuelve resultados
parciales. REQUIRE_NATIVE en página exige ejecución verdaderamente nativa y rechaza
esta estrategia. Valkey no anuncia transacción multicollección ni batch atómico;
los errores de recurso/ejecución Lua pueden producir resultado incierto, no rollback.

Nuevos índices cambian la huella física. Para una colección existente no vacía, detener
todos los escritores, respaldar datos y abrir explícitamente con
`ProjectionUpgrade.REBUILD_OFFLINE`. No mezclar runtimes antiguos y nuevos sobre una
colección. La reconstrucción conserva documentos y revisiones, rehace las proyecciones y
comprueba restricciones nuevas; resolver conflictos de alias antes de reanudar operación.
Los índices adicionales aumentan espacio y coste de escritura: declarar solo los que requiera
la carga de trabajo.
