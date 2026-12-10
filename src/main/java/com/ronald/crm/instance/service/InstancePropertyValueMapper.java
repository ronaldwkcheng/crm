package com.ronald.crm.instance.service;

import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaProperty;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class InstancePropertyValueMapper {

    private final PropertyValueCodec codec;

    public Map<String, Object> toPropertyMap(List<InstancePropertyValue> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (InstancePropertyValue value : values) {
            SchemaProperty property = value.getProperty();
            // A CALCULATED property's own value is materialized and decoded under its resultType -- its
            // propertyType never has a direct decode() branch (see PropertyValueCodec).
            Object decoded = property.getPropertyType() == PropertyType.CALCULATED
                    ? codec.decodeCalculatedResult(property, value.getValue())
                    : codec.decode(property, value.getValue());
            result.put(property.getInternalName(), decoded);
        }
        return result;
    }
}
