# Inicio rápido en español

UniversalMeteor v4 es un framework modular de Java 25 para desarrollar plugins de Minecraft, redes de servidores y aplicaciones independientes, incluyendo APIs HTTP basadas en Javalin. No es obligatorio utilizar todos sus módulos.

## 1. Instalar Meteor en Maven

Verifica que Maven utilice JDK 25:

```powershell
java -version
mvn -version
```

Desde la raíz del proyecto:

```powershell
mvn clean install
```

Para compilar también los perfiles opcionales:

```powershell
mvn -Pintegrations,experimental,future clean install
```

También puedes utilizar `.\mvnw.cmd` en Windows o `./mvnw` en Linux/macOS. Las coordenadas actuales corresponden a `4.0.0-SNAPSHOT`. La instalación anterior las pone en el repositorio Maven local, no publica una nueva versión.

## 2. Elegir únicamente las dependencias necesarias

Importar `meteor-bom` alinea las versiones sin heredar el POM interno de compilación. Ejemplo de una aplicación independiente con Javalin:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>me.blueslime.meteor</groupId>
            <artifactId>meteor-bom</artifactId>
            <version>4.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>me.blueslime.meteor</groupId>
        <artifactId>standalone-javalin</artifactId>
    </dependency>
</dependencies>
```

Si la aplicación necesita una base de datos, añade el motor concreto (por ejemplo `storage-sqlite`), los codecs y el runtime que uses. Si necesitas un plugin de Minecraft, elige módulos de la plataforma apropiada y declara el SDK nativo con `provided` cuando lo suministra el servidor. La ausencia de scope en Maven significa `compile`.

## 3. Crear un backend HTTP

```java
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.standalone.javalin.JavalinHost;

import java.nio.file.Path;
import java.util.Map;

public final class Main {
    public static void main(String[] args) {
        JavalinHost.builder(
            MeteorIdentity.of("demo:backend", "1.0.0"),
            Path.of("data")
        )
            .bind("127.0.0.1", 8080)
            .configure((meteor, config) -> {
                config.routes.get("/health", ctx -> {
                    ctx.json(Map.of("status", "ok"));
                });
            })
            .build()
            .startWithShutdownHook();
    }
}
```

Javalin queda incluido como dependencia transitiva. Este backend puede seguir usando las rutas, opciones, validadores y extensiones nativas de Javalin. El host inicia las features de aplicación antes de aceptar peticiones y retira el servidor HTTP antes de liberar esos servicios. El servidor no se expone fuera del equipo salvo que se configure explícitamente.

Para obtener un ejecutable único, utiliza el ejemplo completo `examples/standalone-javalin` como plantilla para el POM de tu aplicación:

```powershell
mvn -pl :standalone-javalin -am clean install
mvn -f examples/standalone-javalin/pom.xml clean package
java -jar examples/standalone-javalin/target/meteor-javalin-example.jar 8080 data
```

Consulta `http://127.0.0.1:8080/health` y `http://127.0.0.1:8080/async`. No hace falta instalar Javalin por separado.

## 4. Minecraft, almacenamiento y otros sistemas

- [Plataformas de Minecraft](Minecraft-Platforms): elige el host y los servicios concretos.
- [Comandos](Commands): registro declarativo, clases anotadas, argumentos y Brigadier.
- [Storage](Storage): modelos tipados, codecs, consultas y repositorios.
- [Configuración](Configuration-and-Serialization): documentos JSON/YAML y recarga validada.
- [Concurrencia y eventos](Concurrency-Events-and-Logging): ejecutores y scopes propios, sin bloquear hilos nativos.
- [PixelMOTD](PixelMOTD-Architecture): ejemplo de respuestas precompiladas y actualización en segundo plano.
- [Javalin](Standalone-Javalin): configuraciones avanzadas, peticiones asíncronas, integración y empaquetado.

La API y la versión de Java del servidor no son lo mismo que la compatibilidad de protocolo del cliente de Minecraft. Los módulos experimentales tienen límites específicos y requieren validación en su plataforma.

## 5. Licencia y contribuciones

Meteor utiliza Apache-2.0, que permite proyectos personales y comerciales. Mantén los avisos exigidos al redistribuir el software y atribuye UniversalMeteor en los créditos de tu proyecto. Los pull requests son bienvenidos. Consulta [la licencia y guía de contribución](License-and-Contributing).

[Home](Home) · [Getting Started (English)](Getting-Started)
