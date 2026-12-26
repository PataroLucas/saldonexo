package br.com.patarolucas.conciliador;

import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@Profile("demo")
@ConditionalOnProperty(prefix = "local.registration", name = "enabled", havingValue = "true")
public final class LocalRegistrationLoopbackGuard {
    public LocalRegistrationLoopbackGuard(Environment environment) {
        String address = environment.getProperty("server.address", "127.0.0.1").toLowerCase(Locale.ROOT);
        if (!address.equals("127.0.0.1") && !address.equals("::1") && !address.equals("localhost")) {
            throw new IllegalStateException("Local registration requires server.address to be a loopback address");
        }
    }
}
