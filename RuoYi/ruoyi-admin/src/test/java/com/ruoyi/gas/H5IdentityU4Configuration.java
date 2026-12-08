package com.ruoyi.gas;

import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.*;

/** Replace definitions BEFORE any datasource/application initialization, including auto-configured dataSource. */
@TestConfiguration(proxyBeanMethods=false)
class H5IdentityU4Configuration {
    @Bean(destroyMethod="close") H5IdentityU4Fixture identityU4Fixture(Environment env)throws Exception {return new H5IdentityU4Fixture(env);}
    @Bean static BeanFactoryPostProcessor ownedSources(){
        return factory->{
            var registry=(BeanDefinitionRegistry)factory;
            String[] names=factory.getBeanNamesForType(DataSource.class,false,false);
            if(names.length==0)throw new IllegalStateException("no datasource definitions to isolate");
            String primary=java.util.Arrays.asList(names).contains("dynamicDataSource")?"dynamicDataSource":names[0];
            for(String name:names){
                if(factory.containsSingleton(name))throw new IllegalStateException("datasource already initialized: "+name);
                var definition=new RootBeanDefinition(DataSource.class,()->factory.getBean(H5IdentityU4Fixture.class).source);
                definition.setPrimary(name.equals(primary));definition.setDependsOn("identityU4Fixture");
                registry.removeBeanDefinition(name);registry.registerBeanDefinition(name,definition);
            }
            System.out.println("U4_DATASOURCE_DEFINITIONS_ISOLATED: "+String.join(",",names));
        };
    }
}
