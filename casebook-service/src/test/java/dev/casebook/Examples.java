package dev.casebook;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/** Reads the same example files that the demo uses. */
final class Examples {

    private Examples() {
    }

    static CasebookSettings load(String name) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getSystemProperties().put("SHOP_URL", "http://localhost:1");
        try {
            new YamlPropertySourceLoader().load(name, new FileSystemResource("../examples/" + name)).forEach(environment.getPropertySources()::addLast);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Binder.get(environment).bind("casebook", CasebookSettings.class).get();
    }
}
