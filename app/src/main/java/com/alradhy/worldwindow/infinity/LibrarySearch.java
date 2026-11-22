package com.alradhy.worldwindow.infinity;

import java.text.Normalizer;
import java.util.*;

final class LibrarySearch {
    enum Filter { ALL, OFFLINE, PICTURES, FAVOURITES, RECENT, DAYLIGHT, NIGHT, VISITED }
    enum Sort { CATALOG, NAME, REGION, RECENT }

    static String normalize(String value){
        return Normalizer.normalize(value,Normalizer.Form.NFD).toLowerCase(Locale.ROOT)
            .replaceAll("\\p{M}+","").replace('ى','ي').replace('ـ',' ').trim();
    }

    static boolean matches(Scene scene,String query){
        String text=normalize(String.join(" ",scene.title,scene.arabic,scene.category,
            WorldStore.categoryName(scene.category),scene.subtitle,scene.country,scene.search));
        for(String word:normalize(query).split("\\s+"))if(!text.contains(word))return false;
        return true;
    }

    static List<Scene> select(List<Scene> source,WorldStore world,ExperienceStore extras,
                              GalleryStore.Summary pictures,Filter filter,Sort sort){
        List<Scene> output=new ArrayList<>();
        Set<String> favourites=world.favouritePhotoIds();
        Set<String> recent=new HashSet<>(extras.recent());
        Set<String> visited=extras.visited();
        for(Scene scene:source){
            boolean keep;
            switch(filter){
                case OFFLINE:keep=scene.isOffline()||pictures.count(scene)>0;break;
                case PICTURES:keep=pictures.count(scene)>0;break;
                case FAVOURITES:keep=world.favourite(scene)||favourites.contains(scene.id);break;
                case RECENT:keep=recent.contains(scene.id);break;
                case DAYLIGHT:keep=world.daylight(scene).startsWith("Daylight");break;
                case NIGHT:keep=world.daylight(scene).startsWith("Night");break;
                case VISITED:keep=visited.contains(scene.id);break;
                default:keep=true;
            }
            if(keep)output.add(scene);
        }
        Comparator<Scene> name=Comparator.comparing(scene->scene.title,String.CASE_INSENSITIVE_ORDER);
        if(sort==Sort.NAME)output.sort(name);
        if(sort==Sort.REGION)output.sort(Comparator.comparing((Scene scene)->region(scene,world))
            .thenComparing(scene->scene.country,String.CASE_INSENSITIVE_ORDER).thenComparing(name));
        if(sort==Sort.RECENT)output.sort(Comparator.comparingLong((Scene scene)->extras.viewedAt(scene.id)).reversed());
        return output;
    }

    static String region(Scene scene,WorldStore world){
        String zone=world.zone(scene);
        int slash=zone.indexOf('/');
        return slash>0?zone.substring(0,slash):"Other";
    }
}
