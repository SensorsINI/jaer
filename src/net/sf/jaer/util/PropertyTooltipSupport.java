/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package net.sf.jaer.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import javax.swing.JComponent;

/**
 * Provides support for adding tooltips to object properties.
 *
 * @author Tobi
 */
public class PropertyTooltipSupport implements HasPropertyTooltips {

    /**
     * The key,value table of property tooltip strings, maps from key property
     * to value tooltip.
     */
    protected HashMap<String, String> propertyTooltipMap = null;
    /**
     * The key,value table of property group associations, maps from key
     * property to value group. The key the property name and the value is the
     * group name.
     */
    protected HashMap<String, String> property2GroupMap = null;
    
     /**
     * The key,value table of property group associations, maps from key
     * property to value JComponent with the tooltip. The key the property name and the value is the
     * JComponent.
     */
    public HashMap<String, JComponent> property2ComponentMap = new HashMap();
    
    /**
     * The keys are the names of property groups, and the values are lists of
     * properties in the key's group.
     */
    protected HashMap<String, ArrayList<String>> group2PropertyListMap = null;
    /** Tooltip shown on a FilterPanel group header. */
    protected HashMap<String, String> groupTooltipMap = null;

    /**
     * Set of properties that are commonly used bold rendered
     */
    protected HashSet<String> preferredProperties = new HashSet();

    /**
     * Developers can use setPropertyTooltip to add an optional tooltip for a
     * filter property so that the tip is shown as the tooltip for the label or
     * checkbox property in the generated GUI.
     * <p>
     * In netbeans, you can add this macro to ease entering tooltips for filter
     * parameters:
     * <pre>
     * select-word copy-to-clipboard caret-begin-line caret-down "{setPropertyTooltip(\"" paste-from-clipboard "\",\"\");}" insert-break caret-up caret-end-line caret-backward caret-backward caret-backward caret-backward
     * </pre>
     *
     * @param propertyName the name of the property (e.g. an int, float, or
     * boolean, e.g. "dt")
     * @param tooltip the tooltip String to display
     */
    public void setPropertyTooltip(String propertyName, String tooltip) {
        if (propertyTooltipMap == null) {
            propertyTooltipMap = new HashMap<String, String>();
        }
        propertyTooltipMap.put(propertyName.toLowerCase(), tooltip);
    }

    /**
     * Use this key for global parameters in your filter constructor, as in
     * <pre>
     * setPropertyTooltip(TOOLTIP_GROUP_GLOBAL, "propertyName", "property tip string");
     * </pre>
     */
    public static final String TOOLTIP_GROUP_GLOBAL = "Global";

    /**
     * Convenience method to add properties to groups along with adding a tip
     * for the property.
     *
     * @param groupName the property group name.
     * @param propertyName the property name.
     * @param tooltip the tip.
     * @see #TOOLTIP_GROUP_GLOBAL
     */
    public void setPropertyTooltip(String groupName, String propertyName, String tooltip) {
        setPropertyTooltip(propertyName.toLowerCase(), tooltip);
        addPropertyToGroup(groupName, propertyName.toLowerCase());
        // Update the tooltip text if there is already component for this property
        if(property2ComponentMap.containsKey(propertyName)){
            property2ComponentMap.get(propertyName).setToolTipText(tooltip);
        }
    }

    /**
     * @return the tooltip for the property, or for the "do" method that goes with button controls.
     * I.e. developers can make a tooltip for setPropertyTooltip("doClearHistory", "text") for the method
     * doClearHistory() when the property is actually "clearHistory"
     * @param the property name
     */
    @Override
    public String getPropertyTooltip(String propertyName) {
        if (propertyTooltipMap == null) {
            return null;
        }
        String s= propertyTooltipMap.get(propertyName.toLowerCase());
        if(s==null){
            s= propertyTooltipMap.get("do"+propertyName.toLowerCase());
        }
        return s;
    }

    /**
     * Adds a property to a group, creating the group if needed.
     *
     * @param groupName a named parameter group.
     * @param propertyName the property name.
     */
    public void addPropertyToGroup(String groupName, String propertyName) {
        if (property2GroupMap == null) {
            property2GroupMap = new HashMap();
        }
        if (group2PropertyListMap == null) {
            group2PropertyListMap = new HashMap();
        }
        // add the mapping from property to group
        property2GroupMap.put(propertyName.toLowerCase(), groupName);

        // create the list of properties in the group
        ArrayList<String> propList;
        if (!group2PropertyListMap.containsKey(groupName)) {
            propList = new ArrayList<String>(2);
            group2PropertyListMap.put(groupName, propList);
        } else {
            propList = group2PropertyListMap.get(groupName);
        }
        propList.add(propertyName.toLowerCase());
    }

    /**
     * Returns the name of the property group for a property.
     *
     * @param propertyName the property name string.
     * @return the property group name.
     */
    public String getPropertyGroup(String propertyName) {
        if (property2GroupMap == null) {
            return null;
        }
        return property2GroupMap.get(propertyName.toLowerCase());
    }

    /**
     * Gets the list of property names in a particular group.
     *
     * @param groupName the name of the group.
     * @return the ArrayList of property names in the group.
     */
    public ArrayList<String> getPropertyGroupList(String groupName) {
        if (group2PropertyListMap == null) {
            return null;
        }
        return group2PropertyListMap.get(groupName);
    }

    /**
     * Sets the tooltip for a FilterPanel group header.
     *
     * @param groupName the property group name, matching {@link #addPropertyToGroup}
     * @param tooltip the tip; HTML is allowed
     */
    public void setGroupTooltip(String groupName, String tooltip) {
        if (groupTooltipMap == null) {
            groupTooltipMap = new HashMap<>();
        }
        groupTooltipMap.put(groupName, tooltip);
    }

    /**
     * @param groupName the property group name
     * @return the group-header tooltip, or null if none was set
     */
    public String getGroupTooltip(String groupName) {
        if (groupTooltipMap == null || groupName == null) {
            return null;
        }
        return groupTooltipMap.get(groupName);
    }

    /**
     * Returns the set of property groups.
     *
     * @return Set view of property groups.
     */
    public Set<String> getPropertyGroupSet() {
        if (group2PropertyListMap == null) {
            return null;
        }
        return group2PropertyListMap.keySet();
    }

    /**
     * Returns the mapping from property name to group name. If null, no groups
     * have been declared.
     *
     * @return the map, or null if no groups have been declared by adding any
     * properties.
     * @see #property2GroupMap
     */
    public HashMap<String, String> getPropertyGroupMap() {
        return property2GroupMap;
    }

    /**
     * Returns true if the filter has property groups.
     *
     */
    public boolean hasPropertyGroups() {
        return property2GroupMap != null;
    }

    /**
     * Mark a property as bold (commonly used)
     *
     * @param propertyName
     */
    public void markPropertyAsPreferred(String propertyName) {
        preferredProperties.add(propertyName);
    }

    /**
     * Un-mark a property as bold (commonly used)
     *
     * @param propertyName
     */
    public void unmarkPropertyAsPreferred(String propertyName) {
        preferredProperties.remove(propertyName);
    }
    
    /** Returns true if property is marked @Preferred, or if there are no preferred properties
     * 
     * @param propertyName
     * @return true if should be rendered bold
     */
    public boolean isPropertyPreferred(String propertyName){
        return preferredProperties.contains(propertyName) || preferredProperties.isEmpty();
    }
}
