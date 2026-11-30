package io.github.goeroesmonk.java2eagler.patch;

import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.utils.tree.BasicClassProvider;
import net.raphimc.viaproxy.ViaProxy;
import net.raphimc.viaproxy.util.logging.Logger;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;

/**
 * Applies small runtime patches to ViaProxy classes.
 */
public final class Patches {

    private Patches() {
    }

    public static void apply(final ClassLoader pluginClassLoader) {
        try {
            final Instrumentation instrumentation = findInstrumentation();
            if (instrumentation == null) {
                Logger.LOGGER.warn("Java2Eagler: no instrumentation available, can't skip Java SRV records. Add :443 to Eaglercraft server addresses.");
                return;
            }
            final TransformerManager transformerManager = new TransformerManager(new BasicClassProvider(pluginClassLoader));
            transformerManager.hookInstrumentation(instrumentation);
            transformerManager.addTransformer(AddressUtilTransformer.class.getName());
        } catch (Throwable t) {
            Logger.LOGGER.warn("Java2Eagler: failed to patch ViaProxy address parsing. Add :443 to Eaglercraft server addresses.", t);
        }
    }

    private static Instrumentation findInstrumentation() {
        try {
            final Field field = ViaProxy.class.getDeclaredField("instrumentation");
            field.setAccessible(true);
            final Object value = field.get(null);
            if (value instanceof Instrumentation instrumentation) {
                return instrumentation;
            }
        } catch (Throwable ignored) {
        }
        try {
            return net.lenni0451.reflect.Agents.getInstrumentation();
        } catch (Throwable ignored) {
        }
        return null;
    }

}
