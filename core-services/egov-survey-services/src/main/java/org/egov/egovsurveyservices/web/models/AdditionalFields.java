package org.egov.egovsurveyservices.web.models;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;

/**
* AdditionalFields
*/
@Validated
@jakarta.annotation.Generated(value = "org.egov.codegen.SpringBootCodegen", date = "2022-12-27T11:47:19.561+05:30")

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdditionalFields   {
        @JsonProperty("schema")
    

    @Size(min=2,max=64) 

    private String schema = null;

        @JsonProperty("version")
    

    @Min(1)

    private Integer version = null;

        @JsonProperty("fields")
    
  @Valid


    private List<Field> fields = null;


        public AdditionalFields addFieldsItem(Field fieldsItem) {
            if (this.fields == null) {
            this.fields = new ArrayList<>();
            }
        this.fields.add(fieldsItem);
        return this;
        }

}

