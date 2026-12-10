package com.gas.framework.config;

import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

/** Read the profile file itself, before shared environment or command-line overrides. */
final class ProfileYaml
{
    private ProfileYaml() {}

    static String rawValue(Environment environment, String profile, String property, String fallback)
    {
        if (environment instanceof ConfigurableEnvironment configurable)
        {
            for (var source : configurable.getPropertySources())
            {
                if (source instanceof OriginTrackedMapPropertySource file
                        && file.getOrigin(property) instanceof TextResourceOrigin origin)
                {
                    String filename = origin.getResource().getFilename();
                    if (("application-" + profile + ".yml").equals(filename)
                            || ("application-" + profile + ".yaml").equals(filename))
                    {
                        return String.valueOf(file.getProperty(property));
                    }
                }
            }
        }
        return fallback;
    }
}
