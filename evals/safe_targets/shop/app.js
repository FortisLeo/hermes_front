// Offline test shop: no network requests. Cart lives in localStorage.
var PRODUCTS=[{id:1,name:"Blue Mug",price:299},{id:2,name:"Red Mug",price:249},{id:3,name:"Steel Bottle",price:499},{id:4,name:"Desk Lamp",price:899},{id:5,name:"Notebook",price:99}];
function cart(){try{return JSON.parse(localStorage.getItem("cart")||"[]")}catch(e){return[]}}
function save(c){localStorage.setItem("cart",JSON.stringify(c))}
function find(id){return PRODUCTS.filter(function(p){return p.id==id})[0]}
function param(k){var m=new RegExp("[?&]"+k+"=([^&]*)").exec(location.search);return m?decodeURIComponent(m[1].replace(/\+/g," ")):""}
function total(){return cart().reduce(function(s,i){return s+find(i).price},0)}
