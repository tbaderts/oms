// FilterBuilder.tsx - Advanced filter UI for constructing complex queries
import { useDialog } from '../hooks/useKeyboard';
import React, { useRef, useState } from 'react';
import { DomainObjectType, FilterCondition, FilterRule } from '../types/types';
import { MetamodelService } from '../services/MetamodelService';
import { dateTimeService } from '../services/DateTimeService';
import { TODAY_OPERATION, TODAY_VALUE } from '../services/dateFilter';
import { hasValue } from '../services/filterUtils';
import './FilterBuilder.scss';
import Icon from './icons/Icon';

interface FilterBuilderProps {
  domainObject: DomainObjectType;
  currentFilters: FilterCondition[];
  onApply: (filters: FilterCondition[]) => void;
  onClose: () => void;
}

/** One of several values of an enum field (SPEC-0175); they are one text, with commas between. */
const ONE_OF = '__in';

const listed = (value: unknown): string[] => String(value ?? '').split(',').map(entry => entry.trim()).filter(entry => entry !== '');

/** Whether a rule filters: it has a field and a value, or for a range either bound (SPEC-0170). */
const isActive = (rule: FilterRule): boolean => rule.field !== '' && hasValue(rule.operator, rule.value, rule.value2);

/**
 * The instant of a date input. One that still shows the time it was opened with keeps its instant (SPEC-0171):
 * in the hour that comes twice in autumn, the local time does not say which of the two is meant.
 */
const toInstant = (input: string, opened: string | undefined): string =>
  opened && dateTimeService.instantToLocalInput(opened) === input ? opened : dateTimeService.localInputToInstant(input) || input;

const FilterBuilder: React.FC<FilterBuilderProps> = ({
  domainObject,
  currentFilters,
  onApply,
  onClose,
}) => {
  const metamodelService = MetamodelService.getInstance();
  const dialogRef = useDialog<HTMLDivElement>(onClose);
  const filterableFields = metamodelService.getFilterableFields(domainObject);

  // Only goes up, so that no rule gets the id of another one or of a removed one (SPEC-0171)
  const nextRuleId = useRef(0);
  const emptyRule = (): FilterRule => ({ id: `rule-${nextRuleId.current++}`, field: '', operator: '', value: '', value2: undefined });

  const [rules, setRules] = useState<FilterRule[]>(() => {
    if (currentFilters.length > 0) {
      return currentFilters.map((f): FilterRule => {
        const rule = { id: `rule-${nextRuleId.current++}`, field: f.field, operator: f.operation || '', value: f.value, value2: f.value2 };
        const isDate = filterableFields.find(field => field.name === f.field)?.type === 'date';
        if (!isDate || f.operation === TODAY_OPERATION) return rule;
        // A date that could not be read when it was applied is shown as it was typed, to be corrected
        return {
          ...rule,
          value: dateTimeService.instantToLocalInput(f.value) || f.value,
          value2: f.value2 && (dateTimeService.instantToLocalInput(f.value2) || f.value2),
          opened: { value: f.value, value2: f.value2 },
        };
      });
    }
    return [emptyRule()];
  });

  // All available operators
  const allOperators = [
    { value: '', label: 'Equals', types: ['string', 'number', 'date', 'enum', 'boolean'] },
    { value: '__like', label: 'Contains', types: ['string'] },
    { value: '__gt', label: 'Greater Than', types: ['number', 'date'] },
    { value: '__gte', label: 'Greater or Equal', types: ['number', 'date'] },
    { value: '__lt', label: 'Less Than', types: ['number', 'date'] },
    { value: '__lte', label: 'Less or Equal', types: ['number', 'date'] },
    { value: '__between', label: 'Between', types: ['number', 'date'] },
    { value: ONE_OF, label: 'One of', types: ['enum'] },
    // Relative: today's local day, worked out when the filters are sent (SPEC-0132)
    { value: TODAY_OPERATION, label: 'Today', types: ['date'] },
  ];

  // Get operators applicable for a field type. An older oms-core ignores One of and would answer with every
  // row, so it is offered only when the field says that it takes a list; a rule that has it keeps it.
  const getOperatorsForField = (field: typeof filterableFields[0] | undefined, current: string) => {
    if (!field) return allOperators;
    const fieldType = field.type;
    return allOperators.filter(op => op.types.includes(fieldType)
      && (op.value !== ONE_OF || current === ONE_OF || field.filterOperations?.includes('in')));
  };

  const addRule = () => {
    setRules([...rules, emptyRule()]);
  };

  const removeRule = (id: string) => {
    setRules(rules.filter(r => r.id !== id));
  };

  const updateRule = (id: string, updates: Partial<FilterRule>) => {
    setRules(rules.map(r => (r.id === id ? { ...r, ...updates } : r)));
  };

  // Today needs no value: it carries a fixed one so it counts as active; leaving it asks for a value again.
  const changeOperator = (rule: FilterRule, operator: string) => {
    if (operator === TODAY_OPERATION) {
      updateRule(rule.id, { operator, value: TODAY_VALUE, value2: undefined });
    } else if (rule.operator === TODAY_OPERATION) {
      updateRule(rule.id, { operator, value: '', value2: undefined });
    } else if (rule.operator === ONE_OF) {
      // Of several values it is not known which one is meant. One that the field no longer has cannot be shown,
      // and the search ignores it.
      const [value, ...others] = listed(rule.value);
      const known = filterableFields.find(f => f.name === rule.field)?.enumValues?.some(ev => ev.value === value);
      updateRule(rule.id, { operator, value: known && others.length === 0 ? value : '' });
    } else {
      updateRule(rule.id, { operator });
    }
  };

  const handleApply = () => {
    const filters: FilterCondition[] = rules
      .filter(isActive)
      .map(r => {
        const field = filterableFields.find(f => f.name === r.field);
        let value = r.value;
        let value2 = r.value2;
        
        // Convert date values from datetime-local input to ISO-8601 instant format for backend
        if (field?.type === 'date' && r.operator !== TODAY_OPERATION) {
          if (r.value) {
            value = toInstant(r.value, r.opened?.value);
          }
          if (r.value2) {
            value2 = toInstant(r.value2, r.opened?.value2);
          }
        }
        
        return {
          field: r.field,
          operation: r.operator,
          value,
          value2,
        };
      });
    onApply(filters);
  };

  const handleClear = () => {
    setRules([emptyRule()]);
  };

  return (
    <div className="modal-overlay" onClick={onClose}>
      <div className="filter-builder-modal" ref={dialogRef} role="dialog" aria-modal="true" aria-label="Filter Builder" onClick={(e) => e.stopPropagation()}>
        <div className="modal-header">
          <h2>Filter Builder</h2>
          <button className="close-button" onClick={onClose} aria-label="Close"><Icon name="close" size={18} /></button>
        </div>
        
        <div className="modal-body">
          <div className="filter-rules">
            <div className="filter-rules-header">
              <h3>Filter Rules</h3>
              <span className="rule-count">{rules.filter(isActive).length} active</span>
            </div>
            {rules.map(rule => {
              const field = filterableFields.find(f => f.name === rule.field);
              const applicableOperators = getOperatorsForField(field, rule.operator);
              
              // Render value input based on field type
              const renderValueInput = (value: any, onChange: (val: string) => void, placeholder: string) => {
                if (field?.type === 'enum' && field.enumValues) {
                  return (
                    <select
                      aria-label={placeholder}
                      value={value || ''}
                      onChange={(e) => onChange(e.target.value)}
                    >
                      <option value="">Select {field.displayName}...</option>
                      {field.enumValues.map(ev => (
                        <option key={ev.value} value={ev.value}>
                          {ev.label}
                        </option>
                      ))}
                    </select>
                  );
                } else if (field?.type === 'boolean') {
                  return (
                    <select
                      aria-label={placeholder}
                      value={value || ''}
                      onChange={(e) => onChange(e.target.value)}
                    >
                      <option value="">Select...</option>
                      <option value="true">True</option>
                      <option value="false">False</option>
                    </select>
                  );
                } else {
                  return (
                    <input
                      aria-label={placeholder}
                      type={field?.type === 'number' ? 'number' : field?.type === 'date' ? 'datetime-local' : 'text'}
                      value={value || ''}
                      onChange={(e) => onChange(e.target.value)}
                      placeholder={placeholder}
                    />
                  );
                }
              };
              
              // A checkbox for each value, the known ones first; a saved one the field no longer has can be unticked
              const renderChoices = () => {
                const ticked = listed(rule.value);
                const known = field?.enumValues ?? [];
                const choices = [
                  ...known,
                  ...ticked.filter(value => !known.some(ev => ev.value === value)).map(value => ({ value, label: value })),
                ];
                const toggle = (value: string) => updateRule(rule.id, {
                  value: choices.map(ev => ev.value)
                    .filter(choice => ticked.includes(choice) !== (choice === value)).join(','),
                });
                return (
                  <fieldset className="value-choices" aria-label={field?.displayName}>
                    {choices.map(ev => (
                      <label key={ev.value}>
                        <input type="checkbox" checked={ticked.includes(ev.value)} onChange={() => toggle(ev.value)} />
                        {ev.label}
                      </label>
                    ))}
                  </fieldset>
                );
              };

              return (
                <div key={rule.id} className="filter-rule">
                <select
                  aria-label="Field"
                  value={rule.field}
                  onChange={(e) => updateRule(rule.id, { field: e.target.value, operator: '', value: '', value2: undefined, opened: undefined })}
                >
                  <option value="">Select field...</option>
                  {filterableFields.map(f => (
                    <option key={f.name} value={f.name}>
                      {f.displayName}
                    </option>
                  ))}
                </select>

                <select
                  aria-label="Operator"
                  value={rule.operator}
                  onChange={(e) => changeOperator(rule, e.target.value)}
                >
                  {applicableOperators.map(op => (
                    <option key={op.value} value={op.value}>
                      {op.label}
                    </option>
                  ))}
                </select>

                {rule.operator === ONE_OF && renderChoices()}

                {rule.operator !== TODAY_OPERATION && rule.operator !== ONE_OF &&
                  renderValueInput(rule.value, (val) => updateRule(rule.id, { value: val }), 'Value')}

                {rule.operator === '__between' && (
                  renderValueInput(rule.value2, (val) => updateRule(rule.id, { value2: val }), 'Value 2')
                )}

                <button onClick={() => removeRule(rule.id)} className="remove-button" aria-label="Remove rule"><Icon name="close" size={14} /></button>
              </div>
            );
          })}
          </div>

          <div className="add-rule-section">
            <button onClick={addRule} className="add-rule-button">
              Add Rule
            </button>
          </div>
        </div>

        <div className="modal-actions">
          <div className="left-actions">
            <button onClick={handleClear} className="secondary-button">Clear All</button>
          </div>
          <div className="right-actions">
            <button onClick={onClose} className="secondary-button">Cancel</button>
            <button onClick={handleApply} className="primary-button">Apply Filters</button>
          </div>
        </div>
      </div>
    </div>
  );
};

export default FilterBuilder;
